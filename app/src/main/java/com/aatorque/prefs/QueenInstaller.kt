package com.aatorque.prefs

import android.app.Activity
import android.app.DownloadManager
import android.app.KeyguardManager
import android.os.Bundle
import android.os.PowerManager
import android.view.WindowManager
import android.widget.TextView
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.FileProvider
import com.aatorque.stats.BuildConfig
import com.aatorque.stats.DiagnosticLog
import com.aatorque.stats.QueenUpdateShutdown
import com.aatorque.stats.QueenPostInstallRestart
import com.aatorque.stats.QueenPostInstallPolicy
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/**
 * V-Sport's in-app, Play-attributed update path.
 *
 * QueenInstaller deliberately handles only a single-package update of this application. It
 * validates package identity, version direction, and the APK signing certificate before exposing
 * the downloaded file to Android's system package installer.
 */
object QueenInstaller {
    private const val STORE = "queen_installer"
    private const val KEY_DOWNLOAD_ID = "download_id"
    private const val KEY_QUICK_DOWNLOAD = "quick_download"
    private const val KEY_AWAITING_PERMISSION = "awaiting_permission"
    private const val KEY_AUTO_APPROVE_UNTIL = "auto_approve_until"
    private const val KEY_AUTO_APPROVE_INSTALLER = "auto_approve_installer"
    private const val DOWNLOAD_NAME = "queen-installer-update.apk"
    private const val VALIDATED_NAME = "validated-update.apk"
    private const val PLAY_STORE_PACKAGE = "com.android.vending"
    private const val CLEANUP_WINDOW_MS = 15 * 60_000L
    private const val UNLOCK_WAIT_MS = 120_000L
    private const val APK_MIME = "application/vnd.android.package-archive"

    sealed class DownloadState {
        data object None : DownloadState()
        data class Pending(val percent: Int? = null) : DownloadState()
        data class Ready(val apk: File, val versionName: String) : DownloadState()
        data class Failed(val reason: String) : DownloadState()
    }

    sealed class ReleaseState {
        data class NoUpdate(val versionName: String) : ReleaseState()
        data class Available(val versionName: String, val downloadUrl: String, val reinstall: Boolean) : ReleaseState()
        data class Failed(val reason: String) : ReleaseState()
    }

    // Only Quick Controls owns this transaction. No fragment or car activity is retained.
    data class QuickStatus(val busy: Boolean, val downloading: Boolean, val message: String, val cancellable: Boolean = downloading)
    private val quickScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _quickStatus = MutableStateFlow<QuickStatus?>(null)
    val quickStatus = _quickStatus.asStateFlow()
    private var quickJob: Job? = null
    private var hostReady: CompletableDeferred<QueenInstallHostActivity>? = null
    private var phoneHost: QueenInstallHostActivity? = null
    private lateinit var phone: Context
    private fun transactionStore() = phone.getSharedPreferences("queen_quick_transaction", Context.MODE_PRIVATE)

    fun phoneContext(): Context = phone

    fun initialize(context: Context) {
        phone = context.applicationContext
        val store = transactionStore()
        val stage = store.getString("stage", null)
        val installed = runCatching { installedPackageInfo(phone.packageManager, phone.packageName) }.getOrNull()
        val verifiedQuick = installed != null && QueenPostInstallPolicy.verifiedQuick(
            stage, store.getString("target", null), store.getLong("previous_update_time", 0L),
            installed.versionName, installed.lastUpdateTime, store.getLong("verified_update_time", 0L))
        val target = store.getString("target", "") ?: ""
        if (stage in setOf("selected", "enqueued", "validated", "waiting_unlock", "phone_ready", "launch_requested", "launched")) {
            val verified = verifiedQuick
            val outcome = if (verified) "verified" else "interrupted"
            checkpoint(outcome, target, "previous_stage=$stage installed=${installed?.versionName}",
                verifiedAt = if (verified) installed?.lastUpdateTime else null)
            _quickStatus.value = QuickStatus(false, false,
                if (verified) "Version $target installed" else "Update interrupted; check again")
            disarmAutoApprove(phone)
            if (!verified) {
                clearCompletionArm()
                runCatching { cancelQuickDownload(phone) }
            }
        }
        if (installed != null) QueenPostInstallRestart.initialize(phone, installed.versionName, installed.lastUpdateTime, verifiedQuick)
    }

    // Commit the last checkpoint before a package replacement can terminate this process.
    private fun checkpoint(stage: String, target: String, detail: String = "", verifiedAt: Long? = null) {
        val edit = transactionStore().edit().putString("stage", stage).putString("target", target)
        if (verifiedAt != null) edit.putLong("verified_update_time", verifiedAt) else edit.remove("verified_update_time")
        val saved = edit.commit()
        DiagnosticLog.event("QUEEN_AA_INSTALL", "state=$stage version=$target persisted=$saved $detail")
    }

    fun startQuickUpdate(release: ReleaseState.Available) {
        if (quickJob?.isActive == true) return
        val app = phone
        val target = release.versionName
        _quickStatus.value = QuickStatus(true, true, "Downloading $target…")
        quickJob = quickScope.launch {
            var launched = false
            var ownsDownload = false
            try {
                val installed = installedPackageInfo(app.packageManager, app.packageName)
                transactionStore().edit().putLong("previous_update_time", installed.lastUpdateTime).commit()
                clearCompletionArm()
                val restoreLock = !phoneUnlocked(app) &&
                    !(app.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardSecure
                transactionStore().edit().putBoolean("restore_original_lock", restoreLock).commit()
                checkpoint("selected", target, "restore_lock=$restoreLock")
                check(isHandsFreeServiceEnabled(app)) { "Enable hands-free updates on the S10 first" }
                check(app.packageManager.canRequestPackageInstalls()) { "Allow V-Sport Gauges to install apps on the S10 first" }
                val id = withContext(Dispatchers.IO) {
                    enqueue(app, release.downloadUrl, quickControls = true).also { ownsDownload = true }
                }
                checkpoint("enqueued", target, "download_id=$id")
                var finalState: DownloadState = DownloadState.Pending()
                for (attempt in 0 until 1_200) {
                    delay(500L)
                    val state = withContext(Dispatchers.IO) { inspect(app, quickControls = true) }
                    finalState = state
                    if (state !is DownloadState.Pending) break
                    _quickStatus.value = QuickStatus(true, true,
                        "Downloading $target…" + (state.percent?.let { " $it%" } ?: ""))
                }
                val ready = when (val state = finalState) {
                    is DownloadState.Ready -> state
                    is DownloadState.Failed -> error(state.reason)
                    else -> error("Download timed out or disappeared")
                }
                check(ready.versionName == target) { "Downloaded version does not match selected release" }
                checkpoint("validated", target)
                val host = awaitUnlockedPhone(target)
                _quickStatus.value = QuickStatus(true, false, "Validated $target · opening installer")
                checkpoint("shutdown_requested", target)
                check(QueenUpdateShutdown.prepare(app)) { "Torque shutdown not confirmed; update blocked" }
                checkpoint("shutdown_confirmed", target)
                checkpoint("launch_requested", target)
                launched = launch(host ?: app, ready.apk, autoApprove = true)
                finishPhoneHost()
                check(launched) { "System installer unavailable" }
                checkpoint("launched", target)
                _quickStatus.value = QuickStatus(true, false, "Installer requested; awaiting Android")
                // If Android refuses or the prompt is dismissed, don't report success.
                // Successful replacement normally terminates this process; initialize verifies it.
                delay(QueenAutoApprovePolicy.ARM_WINDOW_MS)
                disarmAutoApprove(app)
                clearCompletionArm()
                QueenUpdateShutdown.restore(app)
                checkpoint("not_confirmed", target)
                _quickStatus.value = QuickStatus(false, false, "Installation not confirmed; check again")
            } catch (e: CancellationException) {
                QueenUpdateShutdown.restore(app)
                clearCompletionArm()
                checkpoint("cancelled", target)
                _quickStatus.value = QuickStatus(false, false, "Download cancelled")
                throw e
            } catch (e: Exception) {
                QueenUpdateShutdown.restore(app)
                clearCompletionArm()
                checkpoint("failed", target, "reason=${e.message}")
                _quickStatus.value = QuickStatus(false, false, "Install failed: ${e.message ?: "Unknown error"}")
            } finally {
                finishPhoneHost()
                if (!launched && ownsDownload) withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { cancelQuickDownload(app) }
                }
            }
        }
    }

    fun cancelQuickUpdate() {
        if (_quickStatus.value?.cancellable == true) quickJob?.cancel()
    }

    internal fun phoneUnlocked(context: Context): Boolean =
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive &&
            !(context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked

    private suspend fun awaitUnlockedPhone(target: String): Activity? {
        if (phoneUnlocked(phone)) return null
        val keyguard = (phone.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager)
        checkpoint("waiting_unlock", target, "secure=${keyguard.isKeyguardSecure}")
        _quickStatus.value = QuickStatus(true, false, "Waiting for S10 screen", cancellable = true)

        // Only wake/dismiss a swipe-only keyguard through Android's public Activity API.
        // Never dismiss a secure keyguard or change the device's lock configuration.
        if (!keyguard.isKeyguardSecure) {
            val pending = CompletableDeferred<QueenInstallHostActivity>()
            hostReady = pending
            try {
                phone.startActivity(Intent(phone, QueenInstallHostActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                val host = withTimeoutOrNull(12_000L) { pending.await() }
                if (host != null && !host.isFinishing && phoneUnlocked(phone)) {
                    // Only restore if this transaction actually woke/dismissed the swipe lock.
                    val store = transactionStore()
                    if (store.getBoolean("restore_original_lock", false)) {
                        store.edit().putBoolean("relock_after_done", true).commit()
                    }
                    checkpoint("phone_ready", target, "source=native_host restore_lock=${store.getBoolean("relock_after_done", false)}")
                    return host
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DiagnosticLog.event("QUEEN_PHONE_WAKE_FAILED", "reason=${e.message}")
            }
            finishPhoneHost()
        }

        _quickStatus.value = QuickStatus(true, false, "Unlock the S10 to continue", cancellable = true)
        val unlocked = withTimeoutOrNull(UNLOCK_WAIT_MS) {
            while (!phoneUnlocked(phone)) delay(250L)
            true
        } ?: false
        check(unlocked) { "Phone remained locked or asleep" }
        checkpoint("phone_ready", target, "source=unlocked")
        return null
    }

    internal fun attachPhoneHost(activity: QueenInstallHostActivity): Boolean {
        if (hostReady == null || (phone.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardSecure) return false
        phoneHost = activity
        return true
    }

    internal fun phoneHostReady(activity: QueenInstallHostActivity) {
        if (phoneHost === activity && phoneUnlocked(activity)) hostReady?.complete(activity)
    }

    internal fun detachPhoneHost(activity: QueenInstallHostActivity) {
        if (phoneHost === activity) phoneHost = null
    }

    private fun finishPhoneHost() {
        hostReady?.cancel()
        hostReady = null
        phoneHost?.finish()
        phoneHost = null
    }

    // This arm is separate from the one-shot Update confirmation. It survives replacement
    // but cannot be consumed unless startup has verified the selected APK was installed.
    private fun armCompletion(installer: String) {
        transactionStore().edit().putString("cleanup_installer", installer)
            .putLong("cleanup_until", System.currentTimeMillis() + CLEANUP_WINDOW_MS).commit()
    }

    internal fun completionArm(): AutoApproveArm? {
        val store = transactionStore()
        if (store.getString("stage", null) != "verified") return null
        val installer = store.getString("cleanup_installer", null) ?: return null
        val until = store.getLong("cleanup_until", 0L)
        if (System.currentTimeMillis() > until) {
            clearCompletionArm()
            return null
        }
        if (store.getString("target", null) != BuildConfig.VERSION_NAME) return null
        return AutoApproveArm(until, installer)
    }

    // Snapshot the verified transaction before consuming the one-shot Done arm.
    internal fun relockToken(): Long? {
        val store = transactionStore()
        if (completionArm() == null || !store.getBoolean("relock_after_done", false)) return null
        return store.getLong("previous_update_time", -1L).takeIf { it >= 0L }
    }

    internal fun relockStillCurrent(token: Long): Boolean {
        val store = transactionStore()
        return store.getString("stage", null) == "verified" &&
            store.getString("target", null) == BuildConfig.VERSION_NAME &&
            store.getLong("previous_update_time", -1L) == token &&
            !(phone.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardSecure
    }

    internal fun clearCompletionArm() {
        transactionStore().edit().remove("cleanup_installer").remove("cleanup_until")
            .remove("restore_original_lock").remove("relock_after_done").commit()
    }

    data class AutoApproveArm(val untilMs: Long, val installerPackage: String)

    fun checkLatestRelease(): ReleaseState {
        var connection: HttpsURLConnection? = null
        return try {
            connection = URL(BuildConfig.RELEASE_URL).openConnection() as HttpsURLConnection
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                return ReleaseState.Failed("Update server returned ${connection.responseCode}")
            }
            val response = connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
            val version = response.getString("tag_name").removePrefix("v")
            val comparison = compareReleaseVersions(version, BuildConfig.VERSION_NAME)
                ?: return ReleaseState.Failed("Release version is invalid")
            if (comparison < 0) return ReleaseState.NoUpdate(version)
            val assets = response.getJSONArray("assets")
            val url = (0 until assets.length()).asSequence()
                .map { assets.getJSONObject(it) }
                .firstOrNull { it.getString("name").endsWith(".apk", ignoreCase = true) }
                ?.getString("browser_download_url")
                ?: return ReleaseState.Failed("Latest release has no APK")
            ReleaseState.Available(version, url, reinstall = comparison == 0)
        } catch (e: Exception) {
            ReleaseState.Failed(e.message ?: "Update check failed")
        } finally {
            connection?.disconnect()
        }
    }

    @Synchronized
    fun enqueue(context: Context, url: String, quickControls: Boolean = false): Long {
        val store = prefs(context)
        val previous = store.getLong(KEY_DOWNLOAD_ID, -1L)
        if (previous >= 0L) {
            check(store.getBoolean(KEY_QUICK_DOWNLOAD, false) == quickControls) { "Another Queen download is in progress" }
            (context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).remove(previous)
        }
        disarmAutoApprove(context)
        val destination = File(
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
            DOWNLOAD_NAME
        )
        destination.delete()
        validatedApk(context).delete()

        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle("V-Sport Gauges update")
            .setDescription("QueenInstaller")
            .setMimeType(APK_MIME)
            .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, DOWNLOAD_NAME)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)

        val id = (context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
        prefs(context).edit()
            .putLong(KEY_DOWNLOAD_ID, id)
            .putBoolean(KEY_QUICK_DOWNLOAD, quickControls)
            .putBoolean(KEY_AWAITING_PERMISSION, false)
            .commit()
        return id
    }

    fun isPendingDownload(context: Context, id: Long): Boolean =
        id >= 0L && prefs(context).getLong(KEY_DOWNLOAD_ID, -1L) == id &&
            !prefs(context).getBoolean(KEY_QUICK_DOWNLOAD, false)

    fun isAwaitingPermission(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AWAITING_PERMISSION, false)

    fun cancel(context: Context) {
        val store = prefs(context)
        val id = store.getLong(KEY_DOWNLOAD_ID, -1L)
        if (id >= 0L) {
            (context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).remove(id)
        }
        validatedApk(context).delete()
        store.edit().clear().apply()
    }

    @Synchronized
    fun cancelQuickDownload(context: Context) {
        if (prefs(context).getBoolean(KEY_QUICK_DOWNLOAD, false)) cancel(context)
    }

    @Synchronized
    fun inspect(context: Context, quickControls: Boolean = false): DownloadState {
        if (prefs(context).getBoolean(KEY_QUICK_DOWNLOAD, false) != quickControls) return DownloadState.None
        val id = prefs(context).getLong(KEY_DOWNLOAD_ID, -1L)
        if (id < 0L) return DownloadState.None

        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        manager.query(DownloadManager.Query().setFilterById(id))?.use { cursor ->
            if (!cursor.moveToFirst()) return failed(context, "Downloaded update is no longer available")
            return when (cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))) {
                DownloadManager.STATUS_PENDING,
                DownloadManager.STATUS_PAUSED,
                DownloadManager.STATUS_RUNNING -> {
                    val total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    val bytes = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                    DownloadState.Pending(if (total > 0 && bytes >= 0) ((bytes.toDouble() / total) * 100).toInt().coerceIn(0, 100) else null)
                }

                DownloadManager.STATUS_SUCCESSFUL -> validateDownload(context, manager.getUriForDownloadedFile(id))
                else -> failed(context, "Update download failed")
            }
        }
        return failed(context, "Unable to read the downloaded update")
    }

    fun launch(activity: Context, apk: File, autoApprove: Boolean = false): Boolean {
        if (autoApprove && !isHandsFreeServiceEnabled(activity)) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            if (autoApprove) return false
            prefs(activity).edit().putBoolean(KEY_AWAITING_PERMISSION, true).apply()
            activity.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:${activity.packageName}")
                    if (activity !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
            return false
        }

        val uri = FileProvider.getUriForFile(
            activity,
            "${BuildConfig.APPLICATION_ID}.queeninstaller.files",
            apk
        )
        val install = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
            setDataAndType(uri, APK_MIME)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
            putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
            putExtra(Intent.EXTRA_INSTALLER_PACKAGE_NAME, PLAY_STORE_PACKAGE)
            putExtra("installerPackageName", PLAY_STORE_PACKAGE)
        }
        val installer = findSystemInstaller(activity, install)
            ?: return false
        install.component = installer
        if (autoApprove) {
            armCompletion(installer.packageName)
            armAutoApprove(activity, installer.packageName)
        } else disarmAutoApprove(activity)
        // Arm the incoming process before the installer can replace this one.
        val armed = runCatching {
            val targetVersion = packageInfo(activity.packageManager, apk.absolutePath)?.versionName
            val previous = installedPackageInfo(activity.packageManager, activity.packageName).lastUpdateTime
            !targetVersion.isNullOrBlank() && QueenPostInstallRestart.arm(activity, targetVersion, previous)
        }.getOrDefault(false)
        if (!armed) {
            disarmAutoApprove(activity)
            if (autoApprove) clearCompletionArm()
            return false
        }
        try {
            activity.startActivity(install)
        } catch (e: Exception) {
            QueenPostInstallRestart.clearArm(activity)
            disarmAutoApprove(activity)
            if (autoApprove) clearCompletionArm()
            return false
        }
        prefs(activity).edit()
            .remove(KEY_DOWNLOAD_ID)
            .remove(KEY_QUICK_DOWNLOAD)
            .putBoolean(KEY_AWAITING_PERMISSION, false)
            .apply()
        return true
    }

    fun isHandsFreeServiceEnabled(context: Context): Boolean {
        val expected = ComponentName(context, QueenUpdateAccessibilityService::class.java)
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabled.split(':')
            .mapNotNull(ComponentName::unflattenFromString)
            .any { it == expected }
    }

    fun openHandsFreeSetup(context: Context) {
        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        })
    }

    internal fun autoApproveArm(context: Context): AutoApproveArm? {
        val store = prefs(context)
        val until = store.getLong(KEY_AUTO_APPROVE_UNTIL, 0L)
        val installer = store.getString(KEY_AUTO_APPROVE_INSTALLER, null) ?: return null
        if (System.currentTimeMillis() > until) {
            disarmAutoApprove(context)
            return null
        }
        return AutoApproveArm(until, installer)
    }

    internal fun disarmAutoApprove(context: Context) {
        prefs(context).edit()
            .remove(KEY_AUTO_APPROVE_UNTIL)
            .remove(KEY_AUTO_APPROVE_INSTALLER)
            .apply()
    }

    fun resumeAfterPermission(activity: Activity): Boolean {
        val store = prefs(activity)
        if (store.getBoolean(KEY_QUICK_DOWNLOAD, false)) return false
        if (!store.getBoolean(KEY_AWAITING_PERMISSION, false)) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) return false

        val apk = validatedApk(activity)
        if (!apk.isFile) {
            store.edit().putBoolean(KEY_AWAITING_PERMISSION, false).apply()
            return false
        }
        launch(activity, apk)
        return true
    }

    private fun validateDownload(context: Context, uri: Uri?): DownloadState {
        if (uri == null) return failed(context, "Downloaded update cannot be opened")
        val target = validatedApk(context)
        return try {
            target.parentFile?.mkdirs()
            context.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: return failed(context, "Downloaded update cannot be read")

            val archive = packageInfo(context.packageManager, target.absolutePath)
                ?: return failed(context, "Downloaded file is not a valid APK")
            if (archive.packageName != BuildConfig.APPLICATION_ID) {
                return failed(context, "Downloaded APK is not V-Sport Gauges")
            }

            val installed = installedPackageInfo(context.packageManager, BuildConfig.APPLICATION_ID)
            if (archive.longVersionCodeCompat() < installed.longVersionCodeCompat()) {
                return failed(context, "Downloaded APK is older than the installed version")
            }
            if (signerDigests(archive) != signerDigests(installed)) {
                return failed(context, "Downloaded APK signature does not match V-Sport Gauges")
            }
            DownloadState.Ready(target, archive.versionName ?: "unknown")
        } catch (e: Exception) {
            failed(context, e.message ?: "Update validation failed")
        }
    }

    private fun findSystemInstaller(context: Context, intent: Intent): ComponentName? {
        val systemFlags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
        return context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .firstOrNull { it.activityInfo.applicationInfo.flags and systemFlags != 0 }
            ?.activityInfo
            ?.let { ComponentName(it.packageName, it.name) }
    }

    private fun armAutoApprove(context: Context, installerPackage: String) {
        prefs(context).edit()
            .putLong(
                KEY_AUTO_APPROVE_UNTIL,
                System.currentTimeMillis() + QueenAutoApprovePolicy.ARM_WINDOW_MS
            )
            .putString(KEY_AUTO_APPROVE_INSTALLER, installerPackage)
            .apply()
    }

    private fun versionParts(value: String): List<Int>? {
        val parts = value.split('.').map { it.toIntOrNull() ?: return null }
        return parts.takeIf { it.size == 3 }
    }

    internal fun compareReleaseVersions(remote: String, installed: String): Int? {
        val left = versionParts(remote) ?: return null
        val right = versionParts(installed) ?: return null
        for (index in 0..2) {
            val comparison = left[index].compareTo(right[index])
            if (comparison != 0) return comparison
        }
        return 0
    }

    @Suppress("DEPRECATION")
    private fun packageInfo(pm: PackageManager, path: String): PackageInfo? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        } else {
            pm.getPackageArchiveInfo(path, PackageManager.GET_SIGNING_CERTIFICATES)
        }

    @Suppress("DEPRECATION")
    private fun installedPackageInfo(pm: PackageManager, packageName: String): PackageInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        } else {
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        }

    @Suppress("DEPRECATION")
    private fun PackageInfo.longVersionCodeCompat(): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) longVersionCode else versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun signerDigests(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = info.signingInfo ?: return emptySet()
            signing.apkContentsSigners
        } else {
            info.signatures
        }
        return signatures.orEmpty().mapTo(linkedSetOf()) { signature ->
            MessageDigest.getInstance("SHA-256")
                .digest(signature.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }
    }

    private fun failed(context: Context, reason: String): DownloadState.Failed {
        validatedApk(context).delete()
        prefs(context).edit()
            .remove(KEY_DOWNLOAD_ID)
            .remove(KEY_QUICK_DOWNLOAD)
            .putBoolean(KEY_AWAITING_PERMISSION, false)
            .apply()
        return DownloadState.Failed(reason)
    }

    private fun validatedApk(context: Context) =
        File(File(context.cacheDir, "queen-installer"), VALIDATED_NAME)

    private fun prefs(context: Context) =
        context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
}


/** Native phone-only host for the explicitly selected QueenInstaller transaction. */
class QueenInstallHostActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!QueenInstaller.attachPhoneHost(this)) {
            finish()
            return
        }
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(TextView(this).apply {
            text = "Preparing V-Sport Gauges update…"
            gravity = android.view.Gravity.CENTER
            textSize = 18f
        })
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (keyguard.isKeyguardSecure) {
            finish()
            return
        }
        if (keyguard.isKeyguardLocked) {
            keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    QueenInstaller.phoneHostReady(this@QueenInstallHostActivity)
                }
            })
        } else QueenInstaller.phoneHostReady(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !isFinishing) QueenInstaller.phoneHostReady(this)
    }

    override fun onDestroy() {
        QueenInstaller.detachPhoneHost(this)
        super.onDestroy()
    }
}
