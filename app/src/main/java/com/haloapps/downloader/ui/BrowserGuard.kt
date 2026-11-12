package com.haloapps.downloader.ui

import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream

/** Blocks ad, pop-under and tracking hosts so they can't open extra pages or redirect you. */
object BrowserGuard {
    private val blockedHosts = setOf(
        // Pop-unders, redirect and "click anywhere" ad networks
        "popads.net", "popcash.net", "propellerads.com", "propellerclick.com", "adsterra.com", "adsterratech.com",
        "exoclick.com", "exosrv.com", "juicyads.com", "onclickads.net", "onclkds.com", "onclickalgo.com",
        "hilltopads.net", "hilltopads.com", "adcash.com", "clickadu.com", "galaksion.com", "admaven.com",
        "monetag.com", "trafficjunky.net", "trafficstars.com", "tsyndicate.com", "popmyads.com", "a-ads.com",
        "adskeeper.com", "mgid.com", "revcontent.com", "richpush.co", "pushnami.com", "pushwhy.com",
        "realsrv.com", "bebi.com", "highperformanceformat.com", "profitablegatecpm.com", "displaycontentnetwork.com",
        "whitelistcpm.com", "dolohen.com", "acint.net", "zeydoo.com", "clickaine.com", "ad-maven.com",
        "adnium.com", "adspyglass.com", "pemsrv.com", "a-mo.net", "go.oclasrv.com", "oclasrv.com",
        // Big ad / tracking networks
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com",
        "adnxs.com", "taboola.com", "outbrain.com", "criteo.com", "criteo.net", "amazon-adsystem.com",
        "moatads.com", "scorecardresearch.com", "quantserve.com", "zedo.com", "yieldmo.com", "media.net",
        "pubmatic.com", "rubiconproject.com", "openx.net", "smartadserver.com", "advertising.com",
    )

    private val empty get() = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    fun isBlocked(url: Uri): Boolean {
        val host = url.host?.lowercase() ?: return false
        var h = host
        while (true) {
            if (h in blockedHosts) return true
            val dot = h.indexOf('.')
            if (dot < 0 || h.indexOf('.', dot + 1) < 0) return false
            h = h.substring(dot + 1)
        }
    }

    fun blockedResponse(): WebResourceResponse = empty

    /** Rough "same website" test: compares the last two labels of the host (or three for co.uk-style). */
    fun site(host: String?): String {
        val parts = host?.lowercase()?.removePrefix("www.")?.split('.') ?: return ""
        if (parts.size <= 2) return parts.joinToString(".")
        val secondLevel = parts[parts.size - 2]
        val takeThree = secondLevel.length <= 3 && parts.last().length == 2 // example.co.uk, example.com.au
        return parts.takeLast(if (takeThree) 3 else 2).joinToString(".")
    }

    fun sameSite(a: String?, b: String?): Boolean {
        val sa = site(a?.let { Uri.parse(it).host })
        val sb = site(b?.let { Uri.parse(it).host })
        return sa.isNotEmpty() && sa == sb
    }
}
