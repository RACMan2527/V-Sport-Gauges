package com.aatorque.prefs

import android.app.Activity
import android.app.DownloadManager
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
import java.io.File
import java.security.MessageDigest

/**
 * V-Sport's in-app, Play-attributed update path.
 *
 * Queen Installer deliberately handles only a single-package update of this application. It
 * validates package identity, version direction, and the APK signing certificate before exposing
 * the downloaded file to Android's system package installer.
 */
object QueenInstaller {
    private const val STORE = "queen_installer"
    private const val KEY_DOWNLOAD_ID = "download_id"
    private const val KEY_AWAITING_PERMISSION = "awaiting_permission"
    private const val DOWNLOAD_NAME = "queen-installer-update.apk"
    private const val VALIDATED_NAME = "validated-update.apk"
    private const val PLAY_STORE_PACKAGE = "com.android.vending"
    private const val APK_MIME = "application/vnd.android.package-archive"

    sealed class DownloadState {
        data object None : DownloadState()
        data object Pending : DownloadState()
        data class Ready(val apk: File, val versionName: String) : DownloadState()
        data class Failed(val reason: String) : DownloadState()
    }

    fun enqueue(context: Context, url: String): Long {
        val destination = File(
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
            DOWNLOAD_NAME
        )
        destination.delete()
        validatedApk(context).delete()

        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle("V-Sport Gauges update")
            .setDescription("Queen Installer")
            .setMimeType(APK_MIME)
            .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, DOWNLOAD_NAME)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)

        val id = (context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
        prefs(context).edit()
            .putLong(KEY_DOWNLOAD_ID, id)
            .putBoolean(KEY_AWAITING_PERMISSION, false)
            .apply()
        return id
    }

    fun isPendingDownload(context: Context, id: Long): Boolean =
        id >= 0L && prefs(context).getLong(KEY_DOWNLOAD_ID, -1L) == id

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

    fun inspect(context: Context): DownloadState {
        val id = prefs(context).getLong(KEY_DOWNLOAD_ID, -1L)
        if (id < 0L) return DownloadState.None

        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        manager.query(DownloadManager.Query().setFilterById(id))?.use { cursor ->
            if (!cursor.moveToFirst()) return failed(context, "Downloaded update is no longer available")
            return when (cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))) {
                DownloadManager.STATUS_PENDING,
                DownloadManager.STATUS_PAUSED,
                DownloadManager.STATUS_RUNNING -> DownloadState.Pending

                DownloadManager.STATUS_SUCCESSFUL -> validateDownload(context, manager.getUriForDownloadedFile(id))
                else -> failed(context, "Update download failed")
            }
        }
        return failed(context, "Unable to read the downloaded update")
    }

    fun launch(activity: Activity, apk: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            prefs(activity).edit().putBoolean(KEY_AWAITING_PERMISSION, true).apply()
            activity.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:${activity.packageName}")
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
        findSystemInstaller(activity, install)?.let { install.component = it }
        activity.startActivity(install)
        prefs(activity).edit()
            .remove(KEY_DOWNLOAD_ID)
            .putBoolean(KEY_AWAITING_PERMISSION, false)
            .apply()
        return true
    }

    fun resumeAfterPermission(activity: Activity): Boolean {
        val store = prefs(activity)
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
            .putBoolean(KEY_AWAITING_PERMISSION, false)
            .apply()
        return DownloadState.Failed(reason)
    }

    private fun validatedApk(context: Context) =
        File(File(context.cacheDir, "queen-installer"), VALIDATED_NAME)

    private fun prefs(context: Context) =
        context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
}
