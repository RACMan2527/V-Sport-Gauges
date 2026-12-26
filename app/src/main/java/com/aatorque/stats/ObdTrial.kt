package com.aatorque.stats

import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.aatorque.stats.obd.BluetoothTransport
import com.aatorque.stats.obd.ObdTransport
import java.util.concurrent.Executors
import java.util.Locale

/** One bounded read-only session. Main thread owns lease changes. Never publish into trip data. */
internal object ObdTrial {
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val worker = Executors.newSingleThreadExecutor()
    private val closer = Executors.newSingleThreadExecutor()
    private class Run(val link: ObdTransport, val live: Boolean) {
        @Volatile var cancelled = false
        var reason = "Stopped"
    }
    private var run: Run? = null
    @Volatile var reserved = false
        private set
    val busy get() = run != null
    var status = "Ready"
        private set
    fun comparison(): String {
        if (reserved || busy) return detail
        val f = PidDataManager.process.readTrialFrame()
        return if (f.rpm == null) detail else "Torque ${f.rpm.toInt()} RPM · Last: $detail"
    }
    var detail = "No test yet"
        private set
    var metrics = ""
        private set
    private val timeout = Runnable { stop("Time limit") }
    private fun prefs(c: Context) = c.getSharedPreferences("obd_trial",0)
    fun adapter(c: Context) = prefs(c).getString("label",null) ?: "Select on phone"
    fun select(c: Context, address: String, label: String) {
        prefs(c).edit().putString("address",address).putString("label",label).apply()
    }
    private fun release() {
        handler.removeCallbacks(timeout)
        if (reserved) {
            reserved = false
            TorqueService.resumeAfterRecovery()
        }
    }
    fun stop(reason: String = "Stopped") {
        val task = run
        if (task == null) {
            if (reserved) { status = reason; release() }
            return
        }
        if (task.cancelled) return
        task.reason = reason
        task.cancelled = true
        status = "Closing"
        closer.execute { runCatching { task.link.close() } }
    }
    @android.annotation.SuppressLint("MissingPermission")
    fun start(c: Context, live: Boolean) {
        if (busy) return
        if (!live && reserved) release()
        if (live && (TorqueRecoveryGate.paused || TorqueService.recovering() && !reserved ||
                QueenUpdateShutdown.isPreparing())) { status = "Update or recovery active"; return }
        val link: ObdTransport = if (!live) OfflineElm() else try {
            val addr = prefs(c).getString("address",null)
            val bt = c.getSystemService(BluetoothManager::class.java)?.adapter
            if (addr == null || bt == null || !bt.isEnabled) { status = "Check phone Bluetooth setup"; return }
            val device = bt.bondedDevices.singleOrNull { it.address == addr }
            if (device == null) { status = "Pair adapter on phone"; return }
            if (SharedRoadGps.rollingStationary() == false || (PidDataManager.process.readTrialFrame().kph ?: 0.0) > 0.0) { status = "Park to test"; return }
            if (!reserved) {
                reserved = true
                TorqueService.suspendForRecovery()
                status = "Exit Torque, then Connect"
                detail = "Bindings paused for 90 s"
                metrics = ""
                handler.postDelayed(timeout,90000L)
                return
            }
            BluetoothTransport(device,bt)
        } catch (_: SecurityException) { status = "Allow Nearby devices"; return }
        val task = Run(link,live)
        run = task
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout,if (live) 60000L else 35000L)
        status = if (live) "Connecting" else "Simulator"
        metrics = ""; detail = "Starting"
        worker.execute { execute(task) }
    }
    private fun execute(task: Run) {
        var result = "Complete"
        val samples = mutableMapOf<String, MutableList<Long>>()
        val accepted = mutableMapOf<String,Int>()
        var count = 0
        var valid = 0
        var total = 0L
        var peak = 0L
        val mode = if (task.live) "Native" else "Simulator"
        var initialized = false
        val start = SystemClock.elapsedRealtime()
        try {
            if (task.cancelled) return
            task.link.open()
            val reader = NativeObd(task.link,task.live,{ SystemClock.elapsedRealtime() },
                { command, reply -> DiagnosticLog.event("OBD_TRIAL_REPLY","cmd=$command response=$reply") }) { cmd,elapsed,value ->
                samples.getOrPut(cmd) { mutableListOf() }.add(elapsed)
                if (value != null) accepted[cmd] = (accepted[cmd] ?: 0)+1
                count++; total += elapsed; peak = maxOf(peak,elapsed)
                if (value != null) valid++
                if (count <= 14 || count % 50 == 0)
                    DiagnosticLog.event("OBD_TRIAL_PID","mode=$mode cmd=$cmd ms=$elapsed value=$value")
            }
            if (task.cancelled) return
            reader.initialize()
            initialized = true
            val source: ObdSource = reader
            val deadline = SystemClock.elapsedRealtime() + if (task.live) 30000L else 20000L
            while (!task.cancelled && SystemClock.elapsedRealtime() < deadline) {
                val frame = PidDataManager.process.readTrialFrame(source)
                fun n(d: Double?) = d?.let { String.format(Locale.US,"%.0f",it) } ?: "—"
                val line = "${n(frame.rpm)} RPM · ${n(frame.kph)} km/h · ${n(frame.seconds)} s · ${n(frame.load)}%"
                val stats = "${n(frame.torque)} lb-ft · ${n(frame.hp)} HP · $valid/$count · ${total/count} ms"
                handler.post {
                    if (run === task && !task.cancelled) {
                        status = "$mode · Reading"
                        detail = line
                        metrics = stats
                    }
                }
                Thread.sleep(if (task.live) 100L else 950L)
            }
        } catch (e: Exception) {
            result = when (e.message) {
                "Vehicle moving", "Speed unavailable" -> e.message.orEmpty()
                else -> if (count == 0) "Check adapter / Torque" else "Read interrupted"
            }
            DiagnosticLog.event("OBD_TRIAL_ERROR","mode=$mode type=${e.javaClass.simpleName} count=$count")
        } finally {
            if (initialized && task.live && !task.cancelled) runCatching { task.link.exchange("ATD",1000L) }
            runCatching { task.link.close() }
            val elapsedMs = SystemClock.elapsedRealtime()-start
            handler.post {
                if (run === task) {
                    run = null
                    release()
                    status = "$mode · "+if (task.cancelled) task.reason else result
                    samples.forEach { (cmd, times) ->
                        val sorted = times.sorted()
                        DiagnosticLog.event("OBD_TRIAL_SUMMARY","mode=$mode cmd=$cmd valid=${accepted[cmd] ?: 0} requests=${times.size} p50Ms=${sorted[(times.size-1)/2]} p95Ms=${sorted[(times.size*95-1)/100]} maxMs=${sorted.last()}")
                    }
                    DiagnosticLog.event("OBD_TRIAL_END","status=$status valid=$valid requests=$count totalMs=$total peakMs=$peak elapsedMs=$elapsedMs")
                }
            }
        }
    }
}
