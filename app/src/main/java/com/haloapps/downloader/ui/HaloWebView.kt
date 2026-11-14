package com.haloapps.downloader.ui

import android.content.Context
import android.os.Build
import android.view.View
import android.webkit.WebView

/**
 * A WebView that keeps working while a flow runs and you're in another app.
 *
 * Normally, when Halo goes to the background, Android tells the page it's hidden: the page's
 * timers slow to once a minute, many sites pause their download queues, and the flow's steps
 * time out. While [keepAlive] is on, this view keeps telling the page it's still on screen.
 */
class HaloWebView(context: Context) : WebView(context) {
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(if (keepAlive) View.VISIBLE else visibility)
    }

    companion object {
        @Volatile
        var keepAlive = false
            private set

        private val views = java.util.Collections.newSetFromMap(java.util.WeakHashMap<HaloWebView, Boolean>())

        fun setKeepAlive(on: Boolean) {
            if (keepAlive == on) return
            keepAlive = on
            for (v in views.toList()) v.applyKeepAlive()
        }
    }

    init {
        views += this
        applyKeepAlive()
    }

    private fun applyKeepAlive() {
        post {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                // Important, and not lowered when off screen while a flow runs.
                setRendererPriorityPolicy(RENDERER_PRIORITY_IMPORTANT, !keepAlive)
            }
            if (keepAlive) {
                onResume()
                resumeTimers()
            }
            // Tell the page the real visibility again once the flow is over.
            onWindowVisibilityChanged(windowVisibility)
        }
    }
}
