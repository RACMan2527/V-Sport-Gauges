package com.aatorque.prefs

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.view.Menu
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContract
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.text.isDigitsOnly
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.FragmentTransaction
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.aatorque.datastore.UserPreference
import com.aatorque.datastore.Display
import com.aatorque.stats.App
import com.aatorque.stats.BuildConfig
import com.aatorque.stats.CreditsFragment
import com.aatorque.stats.R
import com.aatorque.stats.TorqueRefresher
import com.aatorque.stats.PublicDocuments
import com.aatorque.stats.RoadDataStorage
import com.aatorque.stats.RoadDataSettings
import com.aatorque.stats.RoadDataManager
import com.aatorque.stats.DiagnosticLog
import com.google.android.material.snackbar.Snackbar
import com.google.protobuf.InvalidProtocolBufferException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import timber.log.Timber
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException


class SettingsActivity : AppCompatActivity(),
    PreferenceFragmentCompat.OnPreferenceStartFragmentCallback {

    private var updateDownloadId = -1L
    private var updateReceiverRegistered = false
    private var nativeUpdateAuthorized = false
    private var nativeUpdateSubmitting = false

    private fun registerUpdateReceiver() {
        if (!updateReceiverRegistered) {
            ContextCompat.registerReceiver(
                this, br, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                ContextCompat.RECEIVER_EXPORTED
            )
            updateReceiverRegistered = true
        }
    }

    val br: BroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
            val completedId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
            if (completedId < 0 || completedId != updateDownloadId) return
            checkUpdateDownload()
        }
    }

    private fun checkUpdateDownload() {
        val completedId = updateDownloadId
        if (completedId < 0 || isFinishing || isDestroyed) return
        val dm = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
        val status = dm.query(DownloadManager.Query().setFilterById(completedId))?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            else DownloadManager.STATUS_FAILED
        } ?: DownloadManager.STATUS_FAILED
        if (status != DownloadManager.STATUS_SUCCESSFUL && status != DownloadManager.STATUS_FAILED) return
        val native = nativeUpdateAuthorized
        updateDownloadId = -1L
        nativeUpdateAuthorized = false
        if (status != DownloadManager.STATUS_SUCCESSFUL) {
            Toast.makeText(this, "Update download failed", Toast.LENGTH_LONG).show()
            return
        }
        val uri = dm.getUriForDownloadedFile(completedId)
        if (uri == null) {
            Toast.makeText(this, "Downloaded APK not available", Toast.LENGTH_LONG).show()
            return
        }
        if (native && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // The original Download & Install action explicitly authorized this self-update.
            submitNativeUpdate(uri)
        } else {
            // Preserve the separately chosen legacy phone installation path.
            AlertDialog.Builder(this).setTitle(R.string.download_complete)
                .setMessage(R.string.download_dialog)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val install = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                        data = uri
                        flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK
                        putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                        putExtra(Intent.EXTRA_INSTALLER_PACKAGE_NAME, "com.android.vending")
                    }
                    applicationContext.startActivity(install)
                }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
    }

    private fun submitNativeUpdate(uri: Uri, cancelSessionId: Int? = null) {
        if (nativeUpdateSubmitting || isFinishing || isDestroyed) return
        nativeUpdateSubmitting = true
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (cancelSessionId != null) {
                        com.aatorque.stats.AppUpdateManager.cancelPendingUpdate(applicationContext, cancelSessionId)
                    }
                    com.aatorque.stats.AppUpdateManager.installDownloaded(applicationContext, uri)
                }
                Toast.makeText(this@SettingsActivity,
                    "Native update submitted. Android may request phone confirmation.",
                    Toast.LENGTH_LONG).show()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: com.aatorque.stats.AppUpdateManager.PendingUpdateException) {
                if (!isFinishing && !isDestroyed) {
                    AlertDialog.Builder(this@SettingsActivity)
                        .setTitle("Previous update pending")
                        .setMessage("Android still has a previous V-Sport Gauges installation session. You can finish it using Android's confirmation, or cancel that session and retry this downloaded update. Your app settings and data will not be cleared.")
                        .setPositiveButton("Cancel previous & retry") { _, _ ->
                            submitNativeUpdate(uri, e.sessionId)
                        }
                        .setNegativeButton("Keep previous update", null).show()
                }
            } catch (e: Exception) {
                if (!isFinishing && !isDestroyed) {
                    AlertDialog.Builder(this@SettingsActivity)
                        .setTitle("Native update not installed")
                        .setMessage(e.message ?: "You can retry from Force Update.")
                        .setPositiveButton(android.R.string.ok, null).show()
                }
            } finally {
                nativeUpdateSubmitting = false
            }
        }
    }

    private fun beginUpdateDownload(url: String, native: Boolean) {
        if (updateDownloadId != -1L || nativeUpdateSubmitting) {
            Toast.makeText(this, "Update already in progress", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            registerUpdateReceiver()
            val request = DownloadManager.Request(Uri.parse(url))
            if (native) {
                request.setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS,
                    "v-sport-gauges-${System.currentTimeMillis()}.apk")
            } else {
                request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS,
                    "v-sport-gauges.apk")
            }
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            val dm = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
            nativeUpdateAuthorized = native
            updateDownloadId = dm.enqueue(request)
            Toast.makeText(this, if (native) "Downloading and installing update…" else
                getString(R.string.download_instructions), Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            nativeUpdateAuthorized = false
            updateDownloadId = -1L
            DiagnosticLog.event("NATIVE_UPDATE", "Download start failed: ${e.javaClass.simpleName}")
            Toast.makeText(this, "Unable to start update download", Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        if (updateReceiverRegistered) {
            unregisterReceiver(br)
            updateReceiverRegistered = false
        }
        super.onDestroy()
    }

    public override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        updateDownloadId = savedInstanceState?.getLong("updateDownloadId", -1L) ?: -1L
        nativeUpdateAuthorized = savedInstanceState?.getBoolean("nativeUpdateAuthorized", false) ?: false
        if (updateDownloadId != -1L) registerUpdateReceiver()
        // Request GPS permission on the phone, never from the Android Auto projection.
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION), 4102)
        }
        supportActionBar!!.setDisplayUseLogoEnabled(true)
        roadPermissionPending = savedInstanceState?.getBoolean("roadPermissionPending") ?: false
        window.decorView.post {
            if (!roadPermissionPending) {
                if (PublicDocuments.hasFolderAccess(this)) promptRoadStorageThenFuel()
                else promptDocumentsFolder()
            }
        }
        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(R.id.settings_fragment, SettingsFragment())
                .commit()
        }
        lifecycleScope.launch(Dispatchers.IO) {
            checkUpdate()
        }
        supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentResumed(fm: FragmentManager, f: Fragment) {
                    super.onFragmentResumed(fm, f)
                    supportActionBar!!.subtitle = when (f) {
                        is SettingsDashboard -> {
                            resources.getString(
                                R.string.pref_data_element_settings,
                                f.dashboardIndex() + 1
                            )
                        }

                        is SettingsPIDFragment -> {
                            f.requireArguments().getCharSequence("title")
                        }

                        else -> {
                            null
                        }
                    }
                    supportActionBar!!.setDisplayHomeAsUpEnabled(f !is SettingsFragment)
                }
            }, false
        )
    }

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menuInflater.inflate(R.menu.settings_menu, menu)
        menu?.findItem(R.id.action_apl)?.isChecked = com.aatorque.stats.AplStatus.enabled(this)
        menu?.findItem(R.id.action_background_sounds)?.isChecked = com.aatorque.stats.BackgroundSounds.enabled(this)
        return true
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean {
        // Handle item selection
        return when (item.itemId) {
            R.id.action_background_sounds -> {
                val enabled = !com.aatorque.stats.BackgroundSounds.enabled(this)
                com.aatorque.stats.BackgroundSounds.setEnabled(this, enabled)
                item.isChecked = enabled
                true
            }
            R.id.action_test_operational_sound, R.id.action_test_failure_sound -> {
                com.aatorque.stats.BackgroundSounds.play(this, item.itemId == R.id.action_test_operational_sound, true)
                true
            }
            R.id.action_apl -> {
                val enabled = !com.aatorque.stats.AplStatus.enabled(this)
                com.aatorque.stats.AplStatus.setEnabled(this, enabled)
                item.isChecked = enabled
                true
            }
            R.id.action_preview -> {
                launchFragment("preview", DashboardPreviewFragment())
                true
            }

            R.id.action_aa_test_screen -> {
                com.aatorque.stats.AaViewport.enableVirtualPreview(this)
                if (supportFragmentManager.findFragmentByTag("preview")?.isVisible == true) {
                    supportFragmentManager.popBackStackImmediate()
                }
                launchFragment("preview", DashboardPreviewFragment())
                true
            }

            R.id.action_reset_test_screen -> {
                AlertDialog.Builder(this)
                    .setTitle(R.string.reset_test_screen)
                    .setMessage(R.string.reset_test_screen_message)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        com.aatorque.stats.AaViewport.reset(this)
                        // Re-enter through the original XML rather than resizing
                        // an already-created virtual dashboard.
                        if (supportFragmentManager.findFragmentByTag("preview")?.isVisible == true) {
                            supportFragmentManager.popBackStackImmediate()
                        }
                        Toast.makeText(this, R.string.reset_test_screen_done, Toast.LENGTH_SHORT).show()
                    }.show()
                true
            }

            R.id.action_export_dashboards -> {
                // Confirm before replacing the saved dashboard export.
                exportFile()
                true
            }

            R.id.action_import_dashboards -> {
                openFile()
                true
            }

            R.id.action_copy_logs -> {
                logsToClipboard()
                true
            }

            R.id.action_credits -> {
                launchFragment("credits", CreditsFragment())
                true
            }

            R.id.force_update -> {
                lifecycleScope.launch(Dispatchers.IO) {
                    if (!checkUpdate(true)) {
                        runOnUiThread {
                            Toast.makeText(this@SettingsActivity, R.string.update_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                true
            }

            android.R.id.home -> {
                onBackPressedDispatcher.onBackPressed()
                true
            }

            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun openFile() {
        importFileLauncher.launch(EXPORT_MIME)
    }

    private fun exportFile() {
        AlertDialog.Builder(this)
            .setTitle(R.string.confirm_dashboard_export_title)
            .setMessage(R.string.confirm_dashboard_export_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.confirm_dashboard_export_action) { _, _ ->
                performExport(null)
            }
            .show()
    }

    private fun launchFragment(
        tag: String,
        fragment: Fragment
    ) {
        val existing = supportFragmentManager.findFragmentByTag(tag)
        if (existing?.isVisible == true) return
        supportFragmentManager.beginTransaction()
            .setTransition(FragmentTransaction.TRANSIT_FRAGMENT_OPEN)
            .replace(
                R.id.settings_fragment,
                existing ?: fragment,
                tag
            )
            .addToBackStack(null)
            .commit()
    }


    private var creatingFuelName = "Fuel-Tracker.json"

    fun startBackgroundFuelWhenReady() {
        if (!getSharedPreferences("background_fuel_activation", Context.MODE_PRIVATE)
                .getBoolean("test_dashboard_viewed", false)) return
        val missing = listOf("Fuel-Tracker.json", "Fuel-Up-History.csv")
            .firstOrNull { PublicDocuments.fuelAccessError(this, it) != null }
        if (missing != null) {
            com.aatorque.stats.DiagnosticLog.event("BACKGROUND_WAITING_FOR_FUEL_ACCESS",
                missing + " " + PublicDocuments.fuelAccessError(this, missing))
            return
        }
        try {
            androidx.core.content.ContextCompat.startForegroundService(this,
                Intent(this, com.aatorque.stats.BackgroundFuelService::class.java))
        } catch (e: Exception) {
            com.aatorque.stats.DiagnosticLog.event("BACKGROUND_START_REQUEST_ERROR",
                e.javaClass.simpleName + " " + e.message)
        }
    }

    private val documentsFolderPicker = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            try {
                PublicDocuments.linkFolder(this, uri, result.data?.flags ?: 0)
                com.aatorque.stats.RoadDataManager.refresh()
                if (com.aatorque.stats.AplStatus.enabled(this)) com.aatorque.stats.AplStatus.requestService(this)
                com.aatorque.stats.DiagnosticLog.event("DOCUMENTS_FOLDER_LINKED")
                com.aatorque.stats.AppStateStore.onFolderAuthorized(this) { ok, error ->
                    if (ok) promptRoadStorageThenFuel()
                    else AlertDialog.Builder(this)
                        .setTitle("Application state recovery")
                        .setMessage("Existing AppState.json could not be recovered: " + error +
                            ". The file has not been replaced.")
                        .setPositiveButton(android.R.string.ok, null).show()
                }
            } catch (e: Exception) {
                Toast.makeText(this, "Folder authorization failed: " + e.message,
                    Toast.LENGTH_LONG).show()
                promptDocumentsFolder()
            }
        }
    }

    private var roadPermissionPending = false
    private var roadPermissionOffered = false

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong("updateDownloadId", updateDownloadId)
        outState.putBoolean("nativeUpdateAuthorized", nativeUpdateAuthorized)
        outState.putBoolean("roadPermissionPending", roadPermissionPending)
        super.onSaveInstanceState(outState)
    }

    private val roadStoragePicker = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) {
        roadPermissionPending = false
        val granted = RoadDataStorage.hasAccess()
        DiagnosticLog.event("ROAD_DATABASE_PERMISSION_RESULT", "granted=$granted source=setup")
        RoadDataManager.refresh()
        // Android's special access screen does not reliably return RESULT_OK.
        // Inspect the actual grant and continue setup even when permission was declined.
        if (!isFinishing && !isDestroyed) promptFuelSetup()
    }

    private fun promptRoadStorageThenFuel() {
        if (isFinishing || isDestroyed || roadPermissionPending) return
        val folderGranted = PublicDocuments.hasFolderAccess(this)
        val directGranted = RoadDataStorage.hasAccess()
        DiagnosticLog.event("ROAD_DATABASE_AUTHORIZATION",
            "source=setup documents=$folderGranted direct=$directGranted")
        RoadDataManager.refresh()
        if (!folderGranted || directGranted || roadPermissionOffered ||
            Build.VERSION.SDK_INT < Build.VERSION_CODES.R || (!RoadDataSettings.enabled(this, "DE") && !RoadDataSettings.enabled(this, "PA"))) {
            promptFuelSetup()
            return
        }
        roadPermissionOffered = true
        AlertDialog.Builder(this)
            .setTitle("Road database storage")
            .setMessage("Allow all files access so V-Sport Gauges can store and read the persistent offline SQLite road database in your approved Documents folder. The normal folder permission alone cannot provide direct SQLite access. You can choose Later and continue using existing gauges.")
            .setPositiveButton("Grant access") { _, _ ->
                roadPermissionPending = true
                DiagnosticLog.event("ROAD_DATABASE_PERMISSION_REQUEST", "source=setup")
                try {
                    roadStoragePicker.launch(Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + packageName)))
                } catch (_: android.content.ActivityNotFoundException) {
                    try {
                        roadStoragePicker.launch(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                    } catch (e: Exception) {
                        roadPermissionPending = false
                        DiagnosticLog.event("ROAD_DATABASE_PERMISSION_ERROR", e.javaClass.simpleName)
                        promptFuelSetup()
                    }
                }
            }
            .setNegativeButton("Later") { _, _ ->
                DiagnosticLog.event("ROAD_DATABASE_PERMISSION_RESULT", "granted=false source=setup deferred=true")
                promptFuelSetup()
            }
            .setOnCancelListener {
                DiagnosticLog.event("ROAD_DATABASE_PERMISSION_RESULT", "granted=false source=setup canceled=true")
                promptFuelSetup()
            }
            .show()
    }

    private fun promptDocumentsFolder() {
        AlertDialog.Builder(this).setTitle("V-Sport Gauges files")
            .setMessage("Select your existing V-Sport Gauges data folder inside Documents to reuse logs, fuel history and other files after reinstall. Documents/V-Sport Gauges is the suggested location. Existing files will not be replaced.")
            .setPositiveButton("Select folder") { _, _ ->
                documentsFolderPicker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                        DocumentsContract.buildDocumentUri(
                            "com.android.externalstorage.documents",
                            "primary:Documents/V-Sport Gauges"))
                })
            }
            .setNegativeButton("Later") { _, _ -> promptFuelSetup() }
            .show()
    }

    private fun promptFuelSetup() {
        val name = listOf("Fuel-Tracker.json", "Fuel-Up-History.csv")
            .firstOrNull { PublicDocuments.fuelAccessError(this, it) != null } ?: run {
                startBackgroundFuelWhenReady()
                return
            }
        if (PublicDocuments.hasFolderAccess(this)) {
            AlertDialog.Builder(this).setTitle("Missing fuel file")
                .setMessage("$name was not found or could not be validated in the selected Documents folder. Existing files are never overwritten. If this file already exists, inspect it before proceeding.")
                .setPositiveButton("Create if missing") { _, _ ->
                    try {
                        require(PublicDocuments.readExisting(this, PublicDocuments.ROOT, name) == null) {
                            "File exists; repair or restore it instead of replacing it"
                        }
                        PublicDocuments.write(this, PublicDocuments.ROOT, name,
                            if (name.endsWith(".json")) "application/json" else "text/csv",
                            PublicDocuments.initialFuelDocument(name))
                        promptFuelSetup()
                    } catch (e: Exception) {
                        Toast.makeText(this, "File not changed: " + e.message,
                            Toast.LENGTH_LONG).show()
                    }
                }.setNegativeButton("Later", null).show()
            return
        }
        com.aatorque.stats.DiagnosticLog.event("FUEL_DOCUMENT_ACCESS_REQUIRED",
            name + " " + PublicDocuments.fuelAccessError(this, name))
        AlertDialog.Builder(this).setTitle("Persistent fuel files")
            .setMessage("Select the existing $name to preserve tank history. Do not create a new file if one exists.")
            .setPositiveButton("Create new") { _, _ ->
                creatingFuelName = name
                createPersistentFuel.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = if (name.endsWith(".json")) "application/json" else "text/csv"
                    putExtra(Intent.EXTRA_TITLE, name)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                })
            }
            .setNeutralButton("Select existing") { _, _ ->
                requestedFuelName = name
                fuelHistoryPicker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                })
            }.setNegativeButton("Later", null).show()
    }

    private val createPersistentFuel = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            try {
                val bytes = PublicDocuments.initialFuelDocument(creatingFuelName)
                contentResolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) }
                PublicDocuments.linkFuelDocument(this, uri, result.data?.flags ?: 0, creatingFuelName)
                Toast.makeText(this, "$creatingFuelName ready", Toast.LENGTH_LONG).show()
                window.decorView.post { promptFuelSetup() }
            } catch (e: Exception) {
                Toast.makeText(this, "Fuel setup failed: " + e.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private val createFuelJson = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            try {
                val source = java.io.File(filesDir, "Fuel-Tracker.json")
                val bytes = source.readBytes()
                val json = JSONObject(String(bytes, Charsets.UTF_8))
                require(json.has("miles") && json.optJSONArray("completed") != null)
                contentResolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) }
                PublicDocuments.linkFuelDocument(this, uri, result.data?.flags ?: 0, "Fuel-Tracker.json")
                Toast.makeText(this, "Fuel-Tracker.json saved and linked", Toast.LENGTH_LONG).show()
                window.decorView.post { promptFuelSetup() }
            } catch (e: Exception) {
                Toast.makeText(this, "Fuel journal export failed: " + e.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private var requestedFuelName = "Fuel-Up-History.csv"

    private val fuelHistoryPicker = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            try {
                PublicDocuments.linkFuelDocument(this, uri, result.data?.flags ?: 0, requestedFuelName)
                Toast.makeText(this, "$requestedFuelName linked for persistent read/write.", Toast.LENGTH_LONG).show()
                window.decorView.post { promptFuelSetup() }
            } catch (e: Exception) {
                Toast.makeText(this, "Fuel history not linked: " + e.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private val exportFileLauncher = registerForActivityResult(ExportFileContract()) { uri: Uri? ->
        if (uri != null) performExport(uri)
    }

    private fun performExport(uri: Uri?) {
        lifecycleScope.launch(Dispatchers.IO) {
            val result = try {
                run {
                    val data = applicationContext.dataStore.updateData { current ->
                        if (current.horizontalBarDisplay.pid.isNotBlank()) current
                        else {
                            val legacyBarSettings = getSharedPreferences(HORIZONTAL_BAR_SETTINGS, Context.MODE_PRIVATE)
                            val pid = current.horizontalBarPid.ifBlank {
                                legacyBarSettings.getString("pid", "0104") ?: "0104"
                            }.removePrefix("torque_").uppercase()
                            val title = current.horizontalBarTitle.ifBlank {
                                legacyBarSettings.getString("title", "PID $pid") ?: "PID $pid"
                            }
                            val min = current.horizontalBarMin.toDoubleOrNull()
                                ?: legacyBarSettings.getString("min", "0")?.toDoubleOrNull() ?: 0.0
                            val max = current.horizontalBarMax.toDoubleOrNull()
                                ?: legacyBarSettings.getString("max", "100")?.toDoubleOrNull() ?: 100.0
                            current.toBuilder().setHorizontalBarDisplay(
                                Display.newBuilder().setPid("torque_$pid").setLabel(title)
                                    .setShowLabel(false).setHorizontalMinValue(min)
                                    .setHorizontalMaxValue(if (max > min) max else min + 100.0)
                                    .setMinValue(min.toInt()).setMaxValue(max.toInt()).build()
                            ).build()
                        }
                    }
                    if (data.horizontalBarDisplay.pid.isBlank()) {
                        throw IOException("Horizontal gauge PID is not saved. Select a PID before exporting.")
                    }
                    val pollingPrefs = getSharedPreferences(TorqueRefresher.PREFS_NAME, Context.MODE_PRIVATE)
                    val pollingInterval = pollingPrefs.getLong(
                        TorqueRefresher.KEY_INTERVAL_MS, TorqueRefresher.DEFAULT_SAMPLE_INTERVAL
                    ).coerceIn(50L, 500L)
                    val exportedData = data.toBuilder()
                        .setPidPollingIntervalMs(pollingInterval.toInt())
                        .setRoadDatabaseOptions(RoadDataSettings.exportOptions(applicationContext)).build()
                    val protobufBytes = ByteArrayOutputStream().use { buffer ->
                        UserPreferenceSerializer.writeTo(exportedData, buffer)
                        buffer.toByteArray()
                    }
                    if (uri == null) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            PublicDocuments.write(applicationContext, PublicDocuments.EXPORTS,
                                "dashboards.pb", EXPORT_MIME, protobufBytes)
                        } else {
                            throw IOException("Public Documents export requires Android 10 or later")
                        }
                    } else {
                        val outputStream = contentResolver.openOutputStream(uri)
                            ?: throw IOException("Could not open selected export destination")
                        outputStream.use { stream ->
                            stream.write(protobufBytes)
                            stream.flush()
                        }
                    }
                    R.string.file_exported_successfully
                }
            } catch (e: Exception) {
                Timber.e(e, "Failed to export dashboard settings")
                R.string.export_failed
            }
            runOnUiThread {
                Toast.makeText(baseContext, result, Toast.LENGTH_SHORT).show()
            }
        }
    }


    private val importFileLauncher = registerForActivityResult(ImportFileContract()) { uri: Uri? ->
        if (uri != null) {
            this@SettingsActivity.lifecycleScope.launch {
                try {
                    val inputBytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IOException("Could not open selected settings file")
                    val hasBarSettings = inputBytes.size >= EXPORT_MAGIC.size &&
                        inputBytes.copyOfRange(0, EXPORT_MAGIC.size).contentEquals(EXPORT_MAGIC)
                    val protobufBytes: ByteArray
                    val importedBarSettings: List<String>?
                    if (hasBarSettings) {
                        DataInputStream(ByteArrayInputStream(inputBytes, EXPORT_MAGIC.size, inputBytes.size - EXPORT_MAGIC.size)).use { input ->
                            val protobufSize = input.readInt()
                            if (protobufSize < 0 || protobufSize > input.available()) {
                                throw IOException("Invalid dashboard settings export")
                            }
                            protobufBytes = ByteArray(protobufSize).also(input::readFully)
                            importedBarSettings = listOf(
                                input.readUTF(), input.readUTF(), input.readUTF(), input.readUTF()
                            )
                        }
                    } else {
                        // Keep compatibility with existing dashboards.pb exports.
                        protobufBytes = inputBytes
                        importedBarSettings = null
                    }
                    val importedPrefs = UserPreference.parseFrom(ByteArrayInputStream(protobufBytes))
                    this@SettingsActivity.applicationContext.dataStore.updateData {
                        val imported = importedPrefs
                        if (importedBarSettings == null) {
                            // Current protobuf exports carry the horizontal PID in field 33.
                            // Older exports may only have the legacy fields 29-32.
                            if (imported.horizontalBarDisplay.pid.isNotBlank()) {
                                imported
                            } else {
                                val pid = imported.horizontalBarPid.removePrefix("torque_")
                                    .uppercase().ifBlank { "0104" }
                                val title = imported.horizontalBarTitle.ifBlank { "PID $pid" }
                                val min = imported.horizontalBarMin.toDoubleOrNull() ?: 0.0
                                val max = imported.horizontalBarMax.toDoubleOrNull() ?: 100.0
                                imported.toBuilder().setHorizontalBarDisplay(
                                    Display.newBuilder().setPid("torque_$pid")
                                        .setLabel(title).setShowLabel(false)
                                        .setHorizontalMinValue(min)
                                        .setHorizontalMaxValue(if (max > min) max else min + 100.0)
                                        .setMinValue(min.toInt()).setMaxValue(max.toInt()).build()
                                ).build()
                            }
                        } else {
                            val pid = importedBarSettings[0].removePrefix("torque_").uppercase()
                            val min = importedBarSettings[2].toDoubleOrNull() ?: 0.0
                            val max = importedBarSettings[3].toDoubleOrNull() ?: 100.0
                            imported.toBuilder().setHorizontalBarDisplay(
                                Display.newBuilder().setPid("torque_$pid")
                                    .setLabel(importedBarSettings[1]).setShowLabel(false)
                                    .setHorizontalMinValue(min)
                                    .setHorizontalMaxValue(if (max > min) max else min + 100.0)
                                    .setMinValue(min.toInt()).setMaxValue(max.toInt()).build()
                            ).build()
                        }
                    }
                    // Older protobuf exports have no polling field (proto3 default zero).
                    // Restore the default 200 ms for those exports.
                    val restoredInterval = importedPrefs.pidPollingIntervalMs
                        .takeIf { it in 50..500 }
                        ?: TorqueRefresher.DEFAULT_SAMPLE_INTERVAL.toInt()
                    TorqueRefresher.setGlobalPollingInterval(applicationContext, restoredInterval.toLong())
                    (supportFragmentManager.findFragmentById(R.id.settings_fragment) as? SettingsFragment)
                        ?.syncPollingIntervalFromStorage()
                    if (importedPrefs.hasRoadDatabaseOptions()) {
                        withContext(Dispatchers.IO) {
                            RoadDataSettings.restoreOptions(applicationContext, importedPrefs.roadDatabaseOptions)
                        }
                        RoadDataManager.refresh()
                        (supportFragmentManager.findFragmentById(R.id.settings_fragment) as? RoadDataSettingsFragment)
                            ?.syncOptionsFromStorage()
                    }
                    Toast.makeText(baseContext, R.string.file_imported_successfully, Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Timber.e(e, "Failed to import dashboard settings")
                    Toast.makeText(
                        baseContext,
                        if (e is InvalidProtocolBufferException) R.string.invalid_settings else R.string.export_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    class ExportFileContract : ActivityResultContract<String, Uri?>() {

        override fun createIntent(context: Context, input: String): Intent {
            return Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                type = EXPORT_MIME
                // Suggest a file name based on the original file name
                putExtra(Intent.EXTRA_TITLE, "dashboards.pb")
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents/V-Sport Gauges/Exports"))
            }
        }

        // This function parses the activity result and returns the URI of the user selected location
        override fun parseResult(resultCode: Int, intent: Intent?): Uri? {
            return if (resultCode == Activity.RESULT_OK) {
                intent?.data
            } else {
                null
            }
        }
    }

    class ImportFileContract : ActivityResultContract<String, Uri?>() {

        override fun createIntent(context: Context, input: String): Intent {
            return Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = input
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents/V-Sport Gauges/Exports"))
            }
        }

        // This function parses the activity result and returns the URI of the user selected location
        override fun parseResult(resultCode: Int, intent: Intent?): Uri? {
            return if (resultCode == Activity.RESULT_OK) {
                intent?.data
            } else {
                null
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        checkUpdateDownload()
        RoadDataManager.refresh()
        if (com.aatorque.stats.AplStatus.enabled(this) && PublicDocuments.hasFolderAccess(this)) com.aatorque.stats.AplStatus.requestService(this)
        val permissionsToRequest: MutableList<String> = ArrayList()
        if (ContextCompat.checkSelfPermission(this, PERMISSION_CAR_VENDOR_EXTENSION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            permissionsToRequest.add(PERMISSION_CAR_VENDOR_EXTENSION)
        }
        if (permissionsToRequest.isNotEmpty()) {
            requestPermissions(permissionsToRequest.toTypedArray(), REQUEST_PERMISSIONS)
            return
        }

    }


    override fun onPreferenceStartFragment(
        caller: PreferenceFragmentCompat,
        pref: Preference
    ): Boolean {
        // Instantiate the new Fragment
        val args = Bundle()
        args.putCharSequence("title", pref.title)
        val prefix = pref.extras.getString("prefix") ?: pref.key
        if (prefix.startsWith("clock_") || prefix.startsWith("display") || prefix.startsWith("horizontal_")) {
            val parts = prefix.split("_")
            assert(parts.size == 3)
            val isClock = parts[0] == "clock"
            val screen = parts[1].toInt()
            val index = parts[2].toInt()
            args.putBoolean("isClock", isClock)
            args.putInt("screen", screen)
            args.putInt("index", index)
        }
        args.putString("prefix", prefix)
        val fragment = supportFragmentManager.fragmentFactory.instantiate(
            classLoader,
            pref.fragment!!
        )
        fragment.arguments = args
        // Replace the existing Fragment with the new Fragment
        supportFragmentManager.beginTransaction()
            .setTransition(FragmentTransaction.TRANSIT_FRAGMENT_OPEN)
            .replace(R.id.settings_fragment, fragment)
            .addToBackStack(null)
            .commit()
        return true
    }

    private fun checkUpdate(force: Boolean =false): Boolean {
        Timber.i("Checking for update")

        var needsUpdate: Boolean? = if (!force) null else true
        var downloadItem: String? = null

        val url = URL(BuildConfig.RELEASE_URL)
        val urlConnection = url.openConnection() as HttpsURLConnection
        urlConnection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        try {
            urlConnection.connect()
        } catch (e: UnknownHostException) {
            return false
        } catch (e: ConnectException) {
            return false
        } catch (e: SSLException) {
            return false
        } catch (e: IOException) {
            return false
        }
        try {
            if (urlConnection.responseCode == HttpURLConnection.HTTP_OK) {
                val response = urlConnection.inputStream.bufferedReader().use {
                    JSONObject(it.readText())
                }
                val tagName = response.getString("tag_name").removePrefix("v")
                val assets = response.getJSONArray("assets")
                for (index in 0 until assets.length()) {
                    val asset = assets.getJSONObject(index)
                    if (asset.getString("name").endsWith(".apk", ignoreCase = true)) {
                        downloadItem = asset.getString("browser_download_url")
                        break
                    }
                }

                val remoteVersion = tagName.split(".").mapNotNull { it.toIntOrNull() }
                val installedVersion = BuildConfig.VERSION_NAME.split(".").mapNotNull { it.toIntOrNull() }
                if (!force && remoteVersion.size == 3 && installedVersion.size == 3) {
                    needsUpdate = (0..2).firstOrNull { remoteVersion[it] != installedVersion[it] }
                        ?.let { remoteVersion[it] > installedVersion[it] } ?: false
                }

            }
        } catch (e: JSONException) {
            Timber.e("Failed to parse json on update check")
        } finally {
            urlConnection.disconnect()
        }


        if (needsUpdate == true && downloadItem != null) {
            val assetUrl = downloadItem
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        AlertDialog.Builder(this)
                            .setTitle(R.string.new_version)
                            .setMessage("Download and install the signed V-Sport Gauges update? Android may require additional confirmation.")
                            .setPositiveButton("Download & Install") { _, _ ->
                                beginUpdateDownload(assetUrl, true)
                            }
                            .setNeutralButton("Phone installer") { _, _ ->
                                beginUpdateDownload(assetUrl, false)
                            }
                            .setNegativeButton(android.R.string.cancel, null).show()
                    } else {
                        Snackbar.make(findViewById(android.R.id.content), R.string.new_version, Snackbar.LENGTH_LONG)
                            .setDuration(10000)
                            .setActionTextColor(resources.getColor(R.color.snackbarBtnText, theme))
                            .setAction(R.string.download) { beginUpdateDownload(assetUrl, false) }.show()
                    }
                }
            }
        }

        return true
    }

    private fun logsToClipboard() {
        val logs = (application as App).logTree.logToString()
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("AA Torque Log", logs.joinToString("\n")))
    }


    companion object {
        private const val REQUEST_PERMISSIONS = 0
        private const val PERMISSION_CAR_VENDOR_EXTENSION =
            "com.google.android.gms.permission.CAR_VENDOR_EXTENSION"
        private val EXPORT_MAGIC = "AATORQUE_SETTINGS_V2\\n".toByteArray(Charsets.UTF_8)
        private const val HORIZONTAL_BAR_SETTINGS = "horizontal_bar_settings"
        const val EXPORT_MIME = "application/octet-stream"
    }
}

