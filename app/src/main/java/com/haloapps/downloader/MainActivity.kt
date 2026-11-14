package com.haloapps.downloader

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.webkit.CookieManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import com.haloapps.downloader.ui.DownloaderApp
import com.haloapps.downloader.ui.DownloaderTheme
import com.haloapps.downloader.ui.MainViewModel
import com.haloapps.downloader.ui.Tab
import com.haloapps.downloader.security.DeviceScanner

class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.WHITE, Color.WHITE),
        )
        super.onCreate(savedInstanceState)
        CookieManager.getInstance() // initialise on the main thread before background use

        setContent {
            DownloaderTheme { DownloaderApp(vm) }
        }

        if (savedInstanceState == null) handleIntent(intent)

        // Background protection: daily phone scan + hourly check of newly installed apps.
        val device = DeviceScanner(this)
        DeviceScanner.schedule(this, device.autoProtect)

        // Needed so the antivirus can warn you about a threat while the app is closed.
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        when {
            intent.getBooleanExtra(EXTRA_OPEN_BROWSER, false) -> {
                vm.closeResults()
                vm.setTab(Tab.BROWSER)
            }
            intent.getBooleanExtra(EXTRA_OPEN_PROTECT, false) -> {
                vm.closeBrowser()
                vm.closeResults()
                vm.setTab(Tab.PROTECT)
            }
            intent.getBooleanExtra(EXTRA_OPEN_DOWNLOADS, false) -> {
                vm.closeBrowser()
                vm.closeResults()
                vm.setTab(Tab.DOWNLOADS)
            }
            intent.action == Intent.ACTION_VIEW && intent.data?.scheme in setOf("http", "https") -> {
                vm.openBrowser(intent.dataString.orEmpty())
            }
            intent.action == Intent.ACTION_SEND -> {
                vm.closeBrowser()
                vm.handleShared(intent.getStringExtra(Intent.EXTRA_TEXT))
            }
        }
    }

    companion object {
        const val EXTRA_OPEN_DOWNLOADS = "open_downloads"
        const val EXTRA_OPEN_PROTECT = "open_protect"
        const val EXTRA_OPEN_BROWSER = "open_browser"
    }
}
