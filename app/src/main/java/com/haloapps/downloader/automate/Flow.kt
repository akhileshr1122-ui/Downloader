package com.haloapps.downloader.automate

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class StepType(val title: String) {
    OPEN("Open page"),
    CLICK("Tap"),
    CLICK_ALL("Tap every one like"),
    TYPE("Type"),
    SELECT("Choose"),
    WAIT_FOR("Wait for"),
    WAIT("Wait"),
    DOWNLOAD_ALL("Download everything on the page"),
    FOR_EACH_LINK("For each link like"),
    REPEAT_NEXT("Repeat on every page — next button"),
    END_LOOP("End of loop"),
    BACK("Go back"),
    /** Loops the steps from `start` up to here once for each item (link) in the list. */
    REPEAT_LIST("Repeat the steps above for more links"),
    /** Not a step in the sequence: a rule that runs whenever a pop-up shows up. */
    ON_POPUP("When a pop-up appears"),
    /** Steps up to the matching LOOP_END repeat (until no more, or N times). */
    LOOP_START("Start loop"),
    LOOP_END("Repeat loop"),
}

/** Settings of a LOOP_START step, stored in its value. */
data class LoopSpec(
    /** null = until there are no more buttons left to tap. */
    val times: Int?,
    /** Go back to the page the loop started on before each round. */
    val returnToPage: Boolean,
) {
    fun encode(): String = JSONObject().put("times", times ?: 0).put("back", returnToPage).toString()

    companion object {
        fun decode(v: String): LoopSpec = runCatching {
            val o = JSONObject(v)
            LoopSpec(o.optInt("times").takeIf { it > 0 }, o.optBoolean("back", true))
        }.getOrDefault(LoopSpec(null, true))

        val OPENERS = setOf(StepType.FOR_EACH_LINK, StepType.LOOP_START)
        val CLOSERS = setOf(StepType.END_LOOP, StepType.LOOP_END)
    }
}

/** Settings of a REPEAT_LIST step, stored in its value. */
data class RepeatSpec(val start: Int, val items: List<String>) {
    fun encode(): String = JSONObject().put("start", start).put("items", JSONArray(items)).toString()

    companion object {
        fun decode(v: String): RepeatSpec = runCatching {
            val o = JSONObject(v)
            val a = o.optJSONArray("items") ?: JSONArray()
            RepeatSpec(o.optInt("start"), (0 until a.length()).map { a.getString(it) }.filter { it.isNotBlank() })
        }.getOrDefault(RepeatSpec(0, emptyList()))
    }
}

/**
 * One step of a flow.
 * - [sig]: how to recognise the element (text, id, classes, link shape…), recorded from your tap.
 * - [value]: URL for OPEN, text for TYPE/SELECT (may contain {{column}}), seconds for WAIT,
 *   file kinds for DOWNLOAD_ALL ("ALL" or e.g. "VIDEO,DOCUMENT").
 */
data class FlowStep(
    val id: String = UUID.randomUUID().toString(),
    val type: StepType,
    val sig: JSONObject? = null,
    val value: String = "",
    val optional: Boolean = false,
    /** Never stored for password fields; the user fills it in the editor. */
    val secret: Boolean = false,
    /** Small JPEG (base64) of what the box/button looked like when recorded or picked. */
    val thumb: String = "",
    /** Inside a loop: tap the next matching one each time round, instead of the same one. */
    val nth: Boolean = false,
) {
    /** Recorded inside a pop-up / dialog. */
    val inPopup: Boolean get() = sig?.optBoolean("popup") == true

    val target: String
        get() = sig?.optString("text")?.takeIf { it.isNotBlank() }?.let { "“${it.take(40)}”" }
            ?: sig?.optString("placeholder")?.takeIf { it.isNotBlank() }?.let { "“${it.take(40)}”" }
            ?: sig?.optString("name")?.takeIf { it.isNotBlank() }?.let { "the ${it.take(30)} field" }
            ?: sig?.optString("tag")?.let { tagName(it) } ?: ""

    val description: String
        get() = when (type) {
            StepType.OPEN -> "Open ${friendlyValue(value).ifBlank { "page" }}"
            StepType.CLICK -> if (nth) "Tap the next $target (a new one each time round)" else "Tap $target"
            StepType.CLICK_ALL -> "Tap every button like $target on the page, one by one"
            StepType.TYPE -> "Type ${if (secret) "••••••" else "“${friendlyValue(value)}”"} into $target"
            StepType.SELECT -> "Choose “$value” in $target"
            StepType.WAIT_FOR -> "Wait until $target appears"
            StepType.WAIT -> "Wait ${value.ifBlank { "3" }} seconds"
            StepType.DOWNLOAD_ALL -> "Download every ${kindsLabel(value)} on the page"
            StepType.FOR_EACH_LINK -> "For each link like $target, open it and…"
            StepType.REPEAT_NEXT -> "Then tap $target and repeat on each page"
            StepType.END_LOOP -> "…then go back to the list"
            StepType.BACK -> "Go back"
            StepType.REPEAT_LIST -> RepeatSpec.decode(value).let { r ->
                "Go back to step ${r.start + 1} and repeat for ${r.items.size} link${if (r.items.size == 1) "" else "s"}"
            }
            StepType.LOOP_START -> LoopSpec.decode(value).let { l ->
                "Start loop — " + (l.times?.let { "repeat $it times" } ?: "repeat until there are no more")
            }
            StepType.LOOP_END -> "Repeat loop"
            StepType.ON_POPUP -> if (sig == null) "Close any pop-up that gets in the way" else "Whenever a pop-up shows $target, tap it"
        }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("type", type.name).put("sig", sig).put("value", value)
        .put("optional", optional).put("secret", secret).put("thumb", thumb).put("nth", nth)

    companion object {
        fun fromJson(o: JSONObject) = FlowStep(
            id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
            type = runCatching { StepType.valueOf(o.getString("type")) }.getOrDefault(StepType.CLICK),
            sig = o.optJSONObject("sig"),
            value = o.optString("value"),
            optional = o.optBoolean("optional"),
            secret = o.optBoolean("secret"),
            thumb = o.optString("thumb"),
            nth = o.optBoolean("nth"),
        )

        private fun tagName(tag: String) = when (tag) {
            "a" -> "the link"
            "button" -> "the button"
            "input" -> "the field"
            "select" -> "the list"
            "textarea" -> "the text box"
            else -> "the element"
        }

        fun friendlyValue(v: String) = v
            .replace(Regex("\\{\\{\\s*(item|link)\\s*\\}\\}"), "each link from the list")

        fun kindsLabel(v: String) = if (v.isBlank() || v == "ALL") "file" else
            v.split(',').joinToString("/") { it.trim().lowercase() }
    }
}

/** The list a flow runs over: one row per run. Columns become {{name}} placeholders. */
data class FlowInput(val columns: List<String>, val rows: List<Map<String, String>>) {
    fun toJson(): JSONObject = JSONObject()
        .put("columns", JSONArray(columns))
        .put("rows", JSONArray().apply { rows.forEach { r -> put(JSONObject(r as Map<*, *>)) } })

    companion object {
        val EMPTY = FlowInput(emptyList(), emptyList())

        fun fromJson(o: JSONObject?): FlowInput {
            if (o == null) return EMPTY
            val cols = o.optJSONArray("columns")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            val rows = o.optJSONArray("rows")?.let { a ->
                (0 until a.length()).map { i ->
                    val r = a.getJSONObject(i)
                    cols.associateWith { c -> r.optString(c) }
                }
            }.orEmpty()
            return FlowInput(cols, rows)
        }
    }
}

data class Flow(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val steps: List<FlowStep>,
    val input: FlowInput = FlowInput.EMPTY,
    /** If a step fails: true = skip to the next row, false = stop the whole run. */
    val skipFailedRows: Boolean = true,
    val updatedAt: Long = System.currentTimeMillis(),
) {
    val usedColumns: Set<String>
        get() = steps.flatMap { Regex("\\{\\{\\s*([^}]+?)\\s*\\}\\}").findAll(it.value).map { m -> m.groupValues[1] }.toList() }.toSet()

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("skip", skipFailedRows).put("at", updatedAt)
        .put("input", input.toJson())
        .put("steps", JSONArray().apply { steps.forEach { put(it.toJson()) } })

    companion object {
        fun fromJson(o: JSONObject) = Flow(
            id = o.optString("id"),
            name = o.optString("name", "Flow"),
            steps = o.optJSONArray("steps")?.let { a -> (0 until a.length()).map { FlowStep.fromJson(a.getJSONObject(it)) } }.orEmpty(),
            input = FlowInput.fromJson(o.optJSONObject("input")),
            skipFailedRows = o.optBoolean("skip", true),
            updatedAt = o.optLong("at"),
        )
    }
}

/** Saved flows. */
class FlowStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("flows", Context.MODE_PRIVATE)
    private val _flows = MutableStateFlow(load())
    val flows = _flows.asStateFlow()

    fun get(id: String): Flow? = _flows.value.firstOrNull { it.id == id }

    fun save(flow: Flow) {
        val f = flow.copy(updatedAt = System.currentTimeMillis())
        persist(listOf(f) + _flows.value.filter { it.id != f.id })
    }

    fun delete(id: String) = persist(_flows.value.filter { it.id != id })

    private fun load(): List<Flow> {
        val arr = runCatching { JSONArray(prefs.getString("flows", "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { runCatching { Flow.fromJson(arr.getJSONObject(it)) }.getOrNull() }
    }

    private fun persist(list: List<Flow>) {
        _flows.value = list.sortedByDescending { it.updatedAt }
        prefs.edit().putString("flows", JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()).apply()
    }
}

/** Replaces {{column}} with the row's value. */
fun fillTemplate(text: String, row: Map<String, String>): String =
    Regex("\\{\\{\\s*([^}]+?)\\s*\\}\\}").replace(text) { m ->
        val key = m.groupValues[1]
        row[key] ?: row.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value ?: ""
    }
