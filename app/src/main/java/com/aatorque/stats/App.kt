package com.aatorque.stats

import android.app.Application
import android.content.Context
import com.aatorque.prefs.QueenInstaller
import com.aatorque.prefs.dataStore
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.acra.config.mailSender
import org.acra.config.toast
import org.acra.data.StringFormat
import org.acra.ktx.initAcra
import timber.log.Timber


class App : Application() {

    // Settings writes must survive a PreferenceFragment being closed immediately.
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val logTree = CacheLogTree()


    override fun onCreate() {
        super.onCreate()
        NativeFeed.active = true
        Timber.plant(logTree)
        DiagnosticLog.initialize(this)
        QueenInstaller.initialize(this)
        applicationScope.launch {
            try {
                val manager = SourceCatalog.process
                val rules = assets.open("pids/torque-associations.psv").bufferedReader().use { it.readText() }
                assets.open(UniversalPidCatalog.ASSET).bufferedReader().use {
                    manager.loadDefinitions(it.readText(),rules,getSharedPreferences("dashboard_pid_aliases",MODE_PRIVATE))
                }
                DiagnosticLog.event("PID_DEFINITIONS","loaded=${manager.definitions?.signals?.size} mode=associations")
            } catch (e: Exception) {
                DiagnosticLog.event("PID_DEFINITIONS","loadFailed=${e.javaClass.simpleName} mode=associations")
            }
        }
        applicationScope.launch {
            try {
                fun asset(path: String) = assets.open(path).bufferedReader().use { it.readText() }
                val manager = SourceCatalog.process
                manager.qualifyDefinitions(asset(EscaladeCandidates.DATA),asset(EscaladeCandidates.CASES))
                DiagnosticLog.event("GM_CATALOG","candidates=${manager.gmCandidates?.entries?.size}")
            } catch (e: Exception) {
                DiagnosticLog.event("GM_CATALOG","disabled=${e.javaClass.simpleName}")
            }
        }
        StartupReleaseMonitor.start(this, applicationScope)
        AppStateStore.initialize(this)
        // Background sessions can start before a dashboard is ever inflated.
        applicationScope.launch {
            this@App.dataStore.data.catch { error ->
                DiagnosticLog.event("DASHBOARD_INVENTORY","readFailed=${error.javaClass.simpleName}")
            }.collect { settings ->
                val configured = settings.screensList.flatMap { screen ->
                    screen.gaugesList + screen.displaysList + screen.horizontalGauge
                }.filter { slot -> !slot.disabled && slot.pid.isNotBlank() }
                    .mapTo(linkedSetOf()) { slot -> slot.pid.removePrefix("torque_") }
                SourceCatalog.process.configureDashboards(configured)
            }
        }
        applicationScope.launch { com.aatorque.prefs.ThrottleDashboardUpgrade.runOnce(this@App) }
        AplRecordingStatsStore.initialize(this)
        RoadDataManager.initialize(this)
        BatterySamplingWorker.schedule(this)
        Timber.plant(object : Timber.Tree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                if (priority >= android.util.Log.WARN) {
                    DiagnosticLog.event("APP_WARNING", "priority=$priority tag=$tag message=$message")
                }
            }
        })
        fixAndroid14Perms()
    }
    
    fun fixAndroid14Perms() {
        for (file in getDir("car_sdk_impl", Context.MODE_PRIVATE).listFiles() ?: emptyArray()) {
            if (file.isDirectory) {
                for (subfile in file.listFiles() ?: emptyArray()) {
                    Timber.i("Setting read only permission for $subfile")
                    subfile.setReadOnly()
                }
            }
            Timber.i("Setting read only permission for $file")
            file.setReadOnly()
        }
    }

    override fun attachBaseContext(base:Context) {
        super.attachBaseContext(base)

        initAcra {
            buildConfigClass = BuildConfig::class.java
            reportFormat = StringFormat.KEY_VALUE_LIST
            toast {
                text = "App crashed. Tap to report."
            }
            mailSender {
                //required
                mailTo = "zgronick+zcrz@gmzil.com".replace("z", "a")
                //defaults to true
                reportAsFile = false
                //defaults to ACRA-report.stacktrace
                reportFileName = "Crash.txt"
            }
        }
    }
}