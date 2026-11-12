package com.haloapps.downloader.security

import android.Manifest
import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Result of checking one installed app. */
data class AppReport(
    val packageName: String,
    val label: String,
    val verdict: Verdict,
    val findings: List<Finding>,
    val installer: String?,
    val sideloaded: Boolean,
    /** Powerful access this app currently has (accessibility, notification access, …). */
    val powers: List<String>,
)

/** One device-level security setting. ok = null means "information only". */
data class DeviceCheck(
    val id: String,
    val title: String,
    val detail: String,
    val ok: Boolean?,
    val fixLabel: String? = null,
)

/**
 * Looks at every app you installed (system apps are skipped) for the behaviour real Android
 * malware shows: banking trojans, spyware/stalkerware, apps faking a trusted name, hidden apps.
 */
class AppScanner(private val context: Context) {
    private val pm = context.packageManager

    private val detailFlags = PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS

    /** Package names of apps you installed (not part of the phone's system image). */
    fun userPackages(): List<String> {
        @Suppress("DEPRECATION")
        val all = if (Build.VERSION.SDK_INT >= 33) pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
        else pm.getInstalledPackages(0)
        return all.filter { p ->
            val ai = p.applicationInfo ?: return@filter false
            (ai.flags and ApplicationInfo.FLAG_SYSTEM) == 0 && p.packageName != context.packageName
        }.map { it.packageName }
    }

    fun isInstalled(pkg: String): Boolean = runCatching { packageInfo(pkg, 0) }.isSuccess

    @Suppress("DEPRECATION")
    private fun packageInfo(pkg: String, flags: Int): PackageInfo =
        if (Build.VERSION.SDK_INT >= 33) pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(flags.toLong()))
        else pm.getPackageInfo(pkg, flags)

    fun installerOf(pkg: String): String? = try {
        if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(pkg).installingPackageName
        else @Suppress("DEPRECATION") pm.getInstallerPackageName(pkg)
    } catch (_: Exception) {
        null
    }

    fun apkPath(pkg: String): String? = runCatching { packageInfo(pkg, 0).applicationInfo?.sourceDir }.getOrNull()

    fun labelOf(pkg: String): String = runCatching {
        packageInfo(pkg, 0).applicationInfo?.loadLabel(pm)?.toString()
    }.getOrNull() ?: pkg

    /** Snapshot of who currently holds powerful access, read once per scan. */
    inner class Access {
        val accessibility: Set<String> = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                .orEmpty().split(':').mapNotNull { it.substringBefore('/').trim().ifBlank { null } }.toSet()
        }.getOrDefault(emptySet())
        val notificationListeners: Set<String> =
            runCatching { NotificationManagerCompat.getEnabledListenerPackages(context) }.getOrDefault(emptySet())
        val deviceAdmins: Set<String> = runCatching {
            (context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager)
                .activeAdmins?.map { it.packageName }?.toSet()
        }.getOrNull().orEmpty()
    }

    fun access() = Access()

    fun analyze(pkg: String, access: Access): AppReport? {
        val info = runCatching { packageInfo(pkg, detailFlags) }
            .recoverCatching { packageInfo(pkg, PackageManager.GET_PERMISSIONS) } // very large apps
            .getOrNull() ?: return null
        val ai = info.applicationInfo ?: return null
        val label = ai.loadLabel(pm).toString()
        val installer = installerOf(pkg)
        val sideloaded = installer !in TRUSTED_STORES && installer !in RESTORE_TOOLS
        val hasIcon = pm.getLaunchIntentForPackage(pkg) != null

        val requested = info.requestedPermissions?.toList().orEmpty()
        val flags = info.requestedPermissionsFlags
        val granted = requested.filterIndexed { i, _ ->
            flags != null && i < flags.size && (flags[i] and PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0
        }.toSet()

        val a11y = pkg in access.accessibility
        val notif = pkg in access.notificationListeners
        val admin = pkg in access.deviceAdmins
        val sms = granted.any { it in ThreatScanner.SMS_PERMS }
        val callLog = Manifest.permission.READ_CALL_LOG in granted
        val overlay = Manifest.permission.SYSTEM_ALERT_WINDOW in requested
        val installsApps = Manifest.permission.REQUEST_INSTALL_PACKAGES in requested
        val mic = Manifest.permission.RECORD_AUDIO in granted
        val location = Manifest.permission.ACCESS_FINE_LOCATION in granted

        val powers = buildList {
            if (a11y) add("Can see and control your screen (accessibility)")
            if (notif) add("Reads all your notifications")
            if (admin) add("Device admin — harder to uninstall")
            if (sms) add("Can read or send SMS")
            if (callLog) add("Can read your call log")
        }

        val findings = mutableListOf<Finding>()

        // 1. Pretending to be a well-known or system app
        val key = label.lowercase(Locale.ROOT).trim()
        val expected = KNOWN_APPS[key]
        if (expected != null && pkg != expected && !pkg.startsWith("$expected.")) {
            findings += Finding(Verdict.DANGEROUS, "Calls itself “$label” but isn't the real app ($expected) — likely a fake")
        } else if (key in SYSTEM_LIKE_NAMES && sideloaded) {
            findings += Finding(Verdict.DANGEROUS, "Calls itself “$label” but wasn't installed from an app store — fake system apps are a common malware trick")
        }

        // 2. Banking-trojan pattern
        val bankerSigns = listOfNotNull(
            "accessibility control".takeIf { a11y },
            "SMS access".takeIf { sms },
            "drawing over other apps".takeIf { overlay },
            "installing other apps".takeIf { installsApps },
            "reading notifications".takeIf { notif },
        )
        if (sideloaded && a11y && bankerSigns.size >= 2) {
            findings += Finding(Verdict.DANGEROUS, "Sideloaded app with ${bankerSigns.joinToString(", ")} — the pattern banking trojans use to steal logins and codes")
        }

        // 3. Spyware / stalkerware pattern
        if (!hasIcon && (a11y || notif || admin)) {
            findings += Finding(Verdict.DANGEROUS, "Hidden app (no icon) with ${powers.joinToString(", ") { it.substringBefore(" (").lowercase() }} — a strong sign of spyware")
        } else if (sideloaded && (a11y || notif) && (mic || location || sms || callLog) && findings.none { it.severity == Verdict.DANGEROUS }) {
            findings += Finding(Verdict.SUSPICIOUS, "Sideloaded app that can watch your screen or notifications and also has microphone, location, SMS or call-log access — check you installed it on purpose")
        }

        // 4. Weaker warning signs
        if (findings.none { it.severity == Verdict.DANGEROUS }) {
            if (sideloaded && !hasIcon) findings += Finding(Verdict.SUSPICIOUS, "Hidden app (no icon) installed from outside an app store")
            if (sideloaded && admin) findings += Finding(Verdict.SUSPICIOUS, "Sideloaded app that made itself device admin, which blocks normal uninstalling")
            if (sideloaded && a11y && bankerSigns.size < 2) findings += Finding(Verdict.SUSPICIOUS, "Sideloaded app with accessibility control — it can read and tap anything on screen")
            if (sideloaded && sms && !a11y) findings += Finding(Verdict.SUSPICIOUS, "Sideloaded app with SMS access — it could read your one-time codes")
            if (sideloaded && ai.targetSdkVersion in 1..22) findings += Finding(Verdict.SUSPICIOUS, "Built for very old Android (target ${ai.targetSdkVersion}) so it gets permissions without asking")
        }

        // Notes
        if (sideloaded) {
            findings += Finding(Verdict.CLEAN, "Installed from outside an app store" + (installer?.let { " (by ${labelOf(it)})" } ?: ""))
        }

        val verdict = findings.maxOfOrNull { it.severity } ?: Verdict.CLEAN
        return AppReport(pkg, label, verdict, findings, installer, sideloaded, powers)
    }

    // ---------- Device settings ----------

    fun deviceChecks(): List<DeviceCheck> {
        val cr = context.contentResolver
        val checks = mutableListOf<DeviceCheck>()

        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        checks += if (keyguard.isDeviceSecure) {
            DeviceCheck("lock", "Screen lock is on", "A PIN, pattern or password protects your phone.", true)
        } else {
            DeviceCheck("lock", "No screen lock", "Anyone who picks up your phone can open it. Set a PIN or password.", false, "Set screen lock")
        }

        val patch = Build.VERSION.SECURITY_PATCH
        val age = runCatching {
            val d = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(patch)!!
            TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis() - d.time)
        }.getOrNull()
        checks += when {
            age == null -> DeviceCheck("patch", "Security update", "Patch level: $patch", null)
            age > 120 -> DeviceCheck("patch", "Security updates are behind", "Last security patch: $patch ($age days ago). Check for a system update.", false, "Check for updates")
            else -> DeviceCheck("patch", "Security updates are current", "Last security patch: $patch.", true)
        }

        val adb = runCatching { Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, 0) == 1 }.getOrDefault(false)
        val dev = runCatching { Settings.Global.getInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1 }.getOrDefault(false)
        checks += when {
            adb -> DeviceCheck("adb", "USB debugging is on", "A computer you plug into can install apps and read data. Turn it off when you're not developing.", false, "Open developer options")
            dev -> DeviceCheck("adb", "Developer options are on", "USB debugging is off, which is the important part.", null, "Open developer options")
            else -> DeviceCheck("adb", "USB debugging is off", "Computers can't control your phone over USB.", true)
        }

        val rooted = ROOT_PATHS.any { File(it).exists() } || Build.TAGS?.contains("test-keys") == true ||
            ROOT_APPS.any { isInstalled(it) }
        checks += if (rooted) {
            DeviceCheck("root", "Phone appears to be rooted", "Root lets apps bypass Android's protections. If you didn't root it yourself, that's a serious warning sign.", false)
        } else {
            DeviceCheck("root", "Not rooted", "Android's app sandbox is intact.", true)
        }

        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val enc = dpm.storageEncryptionStatus
        checks += if (enc == DevicePolicyManager.ENCRYPTION_STATUS_ACTIVE || enc == DevicePolicyManager.ENCRYPTION_STATUS_ACTIVE_PER_USER) {
            DeviceCheck("encryption", "Storage is encrypted", "Your files can't be read if the phone is lost.", true)
        } else {
            DeviceCheck("encryption", "Storage encryption is weak", "Set a screen lock so your data is encrypted with it.", false, "Open security settings")
        }

        checks += DeviceCheck(
            "playprotect", "Google Play Protect",
            "Google's built-in scanner checks apps against its malware database. Make sure it's turned on.",
            null, "Open Play Protect",
        )
        return checks
    }

    companion object {
        val TRUSTED_STORES = setOf(
            "com.android.vending", "com.google.android.feedback", "com.sec.android.app.samsungapps",
            "com.amazon.venezia", "com.huawei.appmarket", "com.xiaomi.market", "com.xiaomi.mipicks",
            "com.heytap.market", "com.oppo.market", "com.bbk.appstore", "org.fdroid.fdroid",
        )

        /** Phone-transfer tools that reinstall your existing apps. */
        val RESTORE_TOOLS = setOf(
            "com.sec.android.easyMover", "com.google.android.apps.restore", "com.android.managedprovisioning",
        )

        /** Real package for apps that fakes most often imitate. */
        val KNOWN_APPS = mapOf(
            "whatsapp" to "com.whatsapp",
            "whatsapp business" to "com.whatsapp.w4b",
            "chrome" to "com.android.chrome",
            "google chrome" to "com.android.chrome",
            "youtube" to "com.google.android.youtube",
            "gmail" to "com.google.android.gm",
            "instagram" to "com.instagram.android",
            "facebook" to "com.facebook.katana",
            "messenger" to "com.facebook.orca",
            "telegram" to "org.telegram.messenger",
            "google play services" to "com.google.android.gms",
            "google play store" to "com.android.vending",
            "play store" to "com.android.vending",
            "netflix" to "com.netflix.mediaclient",
            "tiktok" to "com.zhiliaoapp.musically",
            "snapchat" to "com.snapchat.android",
            "paypal" to "com.paypal.android.p2pmobile",
        )

        val SYSTEM_LIKE_NAMES = setOf(
            "system update", "software update", "android system", "android update", "security update",
            "system service", "system", "settings", "update", "flash player", "adobe flash player",
            "google services", "device care", "battery optimizer", "wifi service", "android services",
        )

        private val ROOT_PATHS = listOf(
            "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su", "/data/local/xbin/su",
            "/data/local/bin/su", "/system/app/Superuser.apk",
        )
        private val ROOT_APPS = listOf("com.topjohnwu.magisk", "eu.chainfire.supersu", "me.weishu.kernelsu")
    }
}
