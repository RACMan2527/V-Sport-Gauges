package com.aatorque.stats

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import java.io.File
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Native self-update pilot. Android remains responsible for package verification
 * and any required user approval. No other package may be installed here.
 */
object AppUpdateManager {
    private const val PREFS = "native_self_update"
    private const val ACTIVE = "active_session"
    private const val STATUS = "status"
    private const val CHANNEL = "app_update"
    private const val NOTIFICATION_ID = 31025
    internal const val ACTION_RESULT = "com.aatorque.stats.NATIVE_UPDATE_RESULT"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun status(context: Context): String = prefs(context).getString(STATUS, "No native update attempted") ?: ""
    private fun record(context: Context, value: String) {
        prefs(context).edit().putString(STATUS, value).commit()
        DiagnosticLog.event("NATIVE_UPDATE", value)
    }

    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo): Set<String> =
        info.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet().orEmpty()

    class PendingUpdateException(val sessionId: Int) :
        IllegalStateException("An update is already pending")

    /** Cancel only the recorded self-update, after explicit user confirmation. */
    @Synchronized
    fun cancelPendingUpdate(context: Context, sessionId: Int) {
        val app = context.applicationContext
        val installer = app.packageManager.packageInstaller
        check(prefs(app).getInt(ACTIVE, -1) == sessionId) { "Update session changed; retry Force Update" }
        val info = installer.getSessionInfo(sessionId)
        if (info != null) {
            check(info.installerPackageName == app.packageName &&
                info.appPackageName == app.packageName && !info.isMultiPackage) {
                "Cannot cancel a session that is not our self-update"
            }
            installer.abandonSession(sessionId)
        }
        prefs(app).edit().remove(ACTIVE).commit()
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.cancel(NOTIFICATION_ID)
        record(app, "User cancelled previous update session $sessionId")
    }

    data class Release(val version: String, val apkUrl: String)

    /** Resolve the same GitHub release endpoint used by phone Force Update. */
    fun latestRelease(): Release {
        val connection = URL(BuildConfig.RELEASE_URL).openConnection() as HttpsURLConnection
        connection.connectTimeout = 15000
        connection.readTimeout = 15000
        connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        try {
            check(connection.responseCode == 200) { "Release lookup failed: HTTP ${connection.responseCode}" }
            val json = connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
            val version = json.getString("tag_name").removePrefix("v")
            require(version.matches(Regex("[0-9]+[.][0-9]+[.][0-9]+"))) { "Invalid release version" }
            val assets = json.getJSONArray("assets")
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                if (asset.getString("name").endsWith(".apk", ignoreCase = true)) {
                    val url = asset.getString("browser_download_url")
                    require(url.startsWith("https://github.com/RACMan2527/V-Sport-Gauges/releases/download/")) {
                        "Unexpected release download URL"
                    }
                    return Release(version, url)
                }
            }
            error("Release has no APK")
        } finally {
            connection.disconnect()
        }
    }

    /** Download to private cache; caller owns the returned file and must delete it. */
    suspend fun downloadRelease(context: Context, release: Release): File {
        val file = File.createTempFile("quick-update-", ".apk", context.cacheDir)
        try {
            val connection = URL(release.apkUrl).openConnection() as HttpsURLConnection
            connection.connectTimeout = 15000
            connection.readTimeout = 15000
            try {
                check(connection.responseCode == 200) { "Download failed: HTTP ${connection.responseCode}" }
                val limit = 256L * 1024 * 1024
                val expected = connection.contentLengthLong
                require(expected <= limit) { "Update APK too large" }
                var received = 0L
                connection.inputStream.use { input ->
                    file.outputStream().use { output ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            received += count
                            require(received <= limit) { "Update APK too large" }
                            output.write(buffer, 0, count)
                        }
                    }
                }
                check(received > 0 && (expected < 0 || received == expected)) { "Incomplete APK download" }
                currentCoroutineContext().ensureActive()
                return file
            } finally {
                connection.disconnect()
            }
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    /** Call on an IO thread, following explicit user authorization. */
    @Synchronized
    @Suppress("DEPRECATION")
    fun installDownloaded(context: Context, source: Uri, canCommit: () -> Boolean = { true }) {
        val app = context.applicationContext
        require(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) { "Native update requires Android 12" }
        val pm = app.packageManager
        require(pm.canRequestPackageInstalls()) { "Allow installs from this app in Android settings first" }
        val installer = pm.packageInstaller
        val previous = prefs(app).getInt(ACTIVE, -1)
        if (previous != -1) {
            if (installer.getSessionInfo(previous) != null) {
                record(app, "Existing update session $previous requires completion or cancellation")
                throw PendingUpdateException(previous)
            }
            prefs(app).edit().remove(ACTIVE).commit()
        }
        val apk = File.createTempFile("verified-update-", ".apk", app.cacheDir)
        var sessionId = -1
        try {
            record(app, "Verifying downloaded APK")
            app.contentResolver.openInputStream(source).use { input ->
                requireNotNull(input) { "Downloaded APK is unavailable" }
                apk.outputStream().use { input.copyTo(it) }
            }
            val installed = pm.getPackageInfo(app.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            val candidate = requireNotNull(pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)) {
                "Invalid APK"
            }
            require(candidate.packageName == app.packageName) { "APK package name does not match" }
            val trusted = signers(installed)
            require(trusted.isNotEmpty() && trusted == signers(candidate)) { "APK signing certificate does not match installed app" }
            require(candidate.longVersionCode >= installed.longVersionCode) { "APK downgrade rejected" }
            require(candidate.applicationInfo?.targetSdkVersion?.let { it >= 29 } == true) { "APK target SDK is too old for native self-update" }

            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(app.packageName)
                setSize(apk.length())
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            sessionId = installer.createSession(params)
            prefs(app).edit().putInt(ACTIVE, sessionId).commit()
            installer.openSession(sessionId).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("base.apk", 0, apk.length()).use { output ->
                        input.copyTo(output)
                        session.fsync(output)
                    }
                }
                val callback = Intent(app, NativeUpdateResultReceiver::class.java)
                    .setAction(ACTION_RESULT)
                    .setPackage(app.packageName)
                val pending = PendingIntent.getBroadcast(app, sessionId, callback,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                val sourceName = pm.getInstallSourceInfo(app.packageName).installingPackageName.orEmpty()
                record(app, "Submitting session $sessionId; version ${candidate.versionName}; signature verified; previousInstaller=$sourceName")
                check(canCommit()) { "Update cancelled: installation no longer authorized" }
                session.commit(pending.intentSender)
            }
        } catch (e: Exception) {
            if (sessionId != -1) {
                runCatching { installer.abandonSession(sessionId) }
                prefs(app).edit().remove(ACTIVE).commit()
            }
            record(app, "Native update failed: ${e.message ?: e.javaClass.simpleName}")
            throw e
        } finally {
            apk.delete()
        }
    }

    @Suppress("DEPRECATION")
    internal fun handleResult(context: Context, intent: Intent) {
        if (intent.action != ACTION_RESULT) return
        val active = prefs(context).getInt(ACTIVE, -1)
        val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        if (active < 0 || active != id) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                record(context, "Android requires confirmation on phone for session $id")
                val confirmation = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirmation != null) {
                    // Let the user open Android's original confirmation UI.
                    // Do not simulate approval or modify the system intent.
                    val action = PendingIntent.getActivity(context, id, confirmation,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                    manager.createNotificationChannel(NotificationChannel(CHANNEL,
                        "Application updates", NotificationManager.IMPORTANCE_HIGH))
                    if (manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE) {
                        manager.notify(NOTIFICATION_ID, Notification.Builder(context, CHANNEL)
                            .setSmallIcon(R.mipmap.ic_launcher)
                            .setContentTitle("V-Sport Gauges update")
                            .setContentText("Android requires confirmation on your phone.")
                            .setContentIntent(action).setAutoCancel(true).build())
                    } else {
                        record(context, "Phone confirmation required; notifications disabled. Cancel native session and use existing phone installer.")
                        runCatching { context.packageManager.packageInstaller.abandonSession(id) }
                        prefs(context).edit().remove(ACTIVE).commit()
                    }
                } else {
                    record(context, "Android requested confirmation but supplied no confirmation intent")
                    runCatching { context.packageManager.packageInstaller.abandonSession(id) }
                    prefs(context).edit().remove(ACTIVE).commit()
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                prefs(context).edit().remove(ACTIVE).commit()
                manager.cancel(NOTIFICATION_ID)
                val sourceName = runCatching { context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName }.getOrNull().orEmpty()
                record(context, "Native update installed successfully; installer=$sourceName")
            }
            else -> {
                prefs(context).edit().remove(ACTIVE).commit()
                manager.cancel(NOTIFICATION_ID)
                record(context, "Native install status $status: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()}")
            }
        }
    }
}

class NativeUpdateResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = AppUpdateManager.handleResult(context, intent)
}
