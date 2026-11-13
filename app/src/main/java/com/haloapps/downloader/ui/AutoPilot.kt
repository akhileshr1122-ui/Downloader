package com.haloapps.downloader.ui

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** One tap you made, described so it can be found again on a similar page. */
data class AutoStep(
    val pageUrl: String,
    val sig: JSONObject,
    /** click = tap the site's element; halo-link / halo-media = Halo's own ⬇ button. */
    val action: String,
    /** Looked like a download control. Other taps (e.g. "Continue") are optional when replaying. */
    val downloadish: Boolean,
) {
    val label: String
        get() = sig.optString("text").ifBlank {
            when (action) {
                "halo-media" -> "⬇ on the video"
                "halo-link" -> "⬇ on the link"
                else -> sig.optString("tag", "button")
            }
        }.replaceFirstChar { it.uppercase() }.take(40)

    fun toJson(): JSONObject = JSONObject().put("page", pageUrl).put("sig", sig).put("action", action).put("dl", downloadish)

    companion object {
        fun fromJson(o: JSONObject) = AutoStep(o.optString("page"), o.optJSONObject("sig") ?: JSONObject(), o.optString("action", "click"), o.optBoolean("dl"))
    }
}

data class AutoRecipe(
    val site: String,
    val steps: List<AutoStep>,
    val enabled: Boolean,
    val learnedAt: Long,
    val runs: Int,
) {
    val summary: String get() = steps.joinToString(" → ") { it.label }
    val id: Long get() = learnedAt
    /** Which pages on the site this routine is for, e.g. "/file/…". */
    val pageKind: String
        get() = Uri.parse(steps.first().pageUrl).pathSegments.joinToString("/", prefix = "/") { seg ->
            if (seg.any { it.isDigit() } || seg.length > 12 || seg.contains('-') || seg.contains('.')) "…" else seg
        }
}

data class AutoRun(val site: String, val index: Int, val total: Int, val label: String)

/**
 * Learns how you download on each site from the taps you make before a download starts,
 * then repeats those taps for you on similar pages.
 */
class AutoPilot(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("autopilot", Context.MODE_PRIVATE)

    private val _recipes = MutableStateFlow(load())
    val recipes = _recipes.asStateFlow()

    private val _run = MutableStateFlow<AutoRun?>(null)
    val run = _run.asStateFlow()

    var learning: Boolean
        get() = prefs.getBoolean("learning", true)
        set(v) = prefs.edit().putBoolean("learning", v).apply()

    private val taps = ArrayDeque<Pair<Long, AutoStep>>()
    private var runRecipe: AutoRecipe? = null
    private var runIndex = 0
    private var lastProgress = 0L
    private val handled = mutableSetOf<String>()

    val isRunning: Boolean get() = runRecipe != null

    // ---------- Learning ----------

    /** A real tap on the page (sent by the page script). */
    fun onTap(json: String) {
        if (isRunning) return
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return
        val step = AutoStep(
            pageUrl = o.optString("url"),
            sig = o.optJSONObject("sig") ?: return,
            action = o.optString("action", "click"),
            downloadish = o.optBoolean("dl"),
        )
        if (!step.pageUrl.startsWith("http")) return
        val now = System.currentTimeMillis()
        taps.addLast(now to step)
        while (taps.size > 12 || (taps.isNotEmpty() && now - taps.first().first > WINDOW_MS)) taps.removeFirst()
    }

    /** You typed an address or searched — taps before this aren't part of the next download. */
    fun reset() = taps.clear()

    /**
     * A download just started. While auto-running, this completes the run. Otherwise the recent
     * taps become the recipe for that site. Returns the recipe if it's new (so we can ask once).
     */
    fun onDownload(): AutoRecipe? {
        if (isRunning) {
            finish()
            return null
        }
        if (!learning) return null
        val now = System.currentTimeMillis()
        var steps = taps.filter { now - it.first <= WINDOW_MS }.map { it.second }
        taps.clear()
        // Drop repeated taps on the same thing.
        steps = steps.fold(mutableListOf<AutoStep>()) { acc, s ->
            val last = acc.lastOrNull()
            if (last == null || last.sig.toString() != s.sig.toString() || last.action != s.action) acc += s
            acc
        }.takeLast(6)
        // Nothing download-like? Then this wasn't a "how I download here" sequence.
        if (steps.none { it.downloadish || it.action != "click" }) return null
        // Leading optional taps (cookie banners etc.) add nothing.
        steps = steps.dropWhile { !it.downloadish && it.action == "click" }
        if (steps.isEmpty()) return null

        val site = BrowserGuard.site(Uri.parse(steps.first().pageUrl).host)
        if (site.isEmpty()) return null
        // One routine per kind of page on a site (a site can have a file page and a video page, say).
        val existing = _recipes.value.firstOrNull { it.site == site && samePageKind(it.steps.first().pageUrl, steps.first().pageUrl) }
        val recipe = AutoRecipe(site, steps, existing?.enabled ?: false, now, existing?.runs ?: 0)
        save(_recipes.value.filter { it !== existing } + recipe)
        return if (existing == null) recipe else null
    }

    fun setEnabled(id: Long, on: Boolean) =
        save(_recipes.value.map { if (it.id == id) it.copy(enabled = on) else it })

    fun delete(id: Long) = save(_recipes.value.filter { it.id != id })

    // ---------- Replaying ----------

    /** Should we start auto-downloading on this page? */
    fun recipeFor(url: String): AutoRecipe? {
        if (isRunning || url in handled) return null
        val site = BrowserGuard.site(Uri.parse(url).host)
        return _recipes.value.firstOrNull { it.site == site && it.enabled && samePageKind(it.steps.first().pageUrl, url) }
    }

    fun start(recipe: AutoRecipe, url: String) {
        handled += url
        runRecipe = recipe
        runIndex = 0
        lastProgress = System.currentTimeMillis()
        publish()
    }

    fun currentStep(): AutoStep? = runRecipe?.steps?.getOrNull(runIndex)
    fun currentIndex() = runIndex

    /** The step was done. Returns the next step, or null if that was the last. */
    fun advance(): AutoStep? {
        val r = runRecipe ?: return null
        runIndex++
        lastProgress = System.currentTimeMillis()
        publish()
        return r.steps.getOrNull(runIndex)
    }

    fun stalledFor(): Long = System.currentTimeMillis() - lastProgress

    fun stop() {
        runRecipe = null
        _run.value = null
    }

    private fun finish() {
        val r = runRecipe ?: return
        save(_recipes.value.map { if (it.id == r.id) it.copy(runs = it.runs + 1) else it })
        stop()
    }

    private fun publish() {
        val r = runRecipe ?: return
        val step = r.steps.getOrNull(runIndex)
        _run.value = AutoRun(r.site, runIndex, r.steps.size, step?.label ?: "Waiting for the download")
    }

    // ---------- Storage ----------

    private fun load(): List<AutoRecipe> {
        val arr = runCatching { JSONArray(prefs.getString("recipes", "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val steps = o.optJSONArray("steps") ?: return@mapNotNull null
            AutoRecipe(
                site = o.optString("site"),
                steps = (0 until steps.length()).map { AutoStep.fromJson(steps.getJSONObject(it)) },
                enabled = o.optBoolean("enabled"),
                learnedAt = o.optLong("at"),
                runs = o.optInt("runs"),
            )
        }
    }

    private fun save(list: List<AutoRecipe>) {
        _recipes.value = list.sortedByDescending { it.learnedAt }
        val arr = JSONArray()
        list.forEach { r ->
            arr.put(
                JSONObject().put("site", r.site).put("enabled", r.enabled).put("at", r.learnedAt).put("runs", r.runs)
                    .put("steps", JSONArray().apply { r.steps.forEach { put(it.toJson()) } })
            )
        }
        prefs.edit().putString("recipes", arr.toString()).apply()
    }

    companion object {
        private const val WINDOW_MS = 3 * 60_000L

        /** Same site and same page shape (e.g. /file/123/name vs /file/456/other). */
        fun samePageKind(a: String, b: String): Boolean {
            val ua = Uri.parse(a)
            val ub = Uri.parse(b)
            if (BrowserGuard.site(ua.host) != BrowserGuard.site(ub.host)) return false
            val pa = ua.pathSegments
            val pb = ub.pathSegments
            if (pa.size != pb.size) return false
            fun variable(s: String) = s.any { it.isDigit() } || s.length > 12 || s.contains('-') || s.contains('.')
            return pa.indices.all { i -> pa[i] == pb[i] || (variable(pa[i]) && variable(pb[i])) }
        }
    }
}
