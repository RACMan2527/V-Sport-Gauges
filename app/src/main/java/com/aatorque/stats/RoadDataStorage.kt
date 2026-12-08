package com.aatorque.stats

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import java.io.File

/** Direct shared-storage access is optional; existing SAF-backed files remain independent. */
internal object RoadDataStorage {
    fun hasAccess(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        Environment.isExternalStorageManager()

    @Suppress("DEPRECATION")
    fun directory(context: Context): File {
        check(hasAccess()) { "Road database storage permission required" }
        val internal = Environment.getExternalStorageDirectory().canonicalFile
        val root = File(internal, PublicDocuments.selectedRoot(context)).canonicalFile
        val documents = File(internal, Environment.DIRECTORY_DOCUMENTS).canonicalFile
        require(root.path.startsWith(documents.path + File.separator)) { "Road Data must be inside Documents" }
        val folder = File(root, "Road Data").canonicalFile
        require(folder.parentFile == root) { "Invalid Road Data directory" }
        check(folder.isDirectory || folder.mkdirs() || folder.isDirectory) { "Cannot create Road Data directory" }
        return folder
    }

    fun availableBytes(context: Context): Long = StatFs(directory(context).path).availableBytes
}
