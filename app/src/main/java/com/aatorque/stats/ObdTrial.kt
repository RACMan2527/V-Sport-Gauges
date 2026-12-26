package com.aatorque.stats

import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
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
    private class Run(val link: ObdTransport, val live: Boolean, val coolant: Boolean, val drive: Boolean) {
        @Volatile var cancelled = false
        var reason = "Stopped"
    }
    private var run: Run? = null
    @Volatile var reserved = false
        private set
    private var pending: Any? = null
    private var preferred: Int? = null
    val driving get() = run?.drive == true && run?.cancelled == false
    val busy get() = run != null || pending != null
    private var stageAt = 0L
    fun progress(): String {
        if (!busy && !reserved) return status
        val elapsed = (SystemClock.elapsedRealtime()-stageAt).coerceAtLeast(0L)/1000L
        return "$status · $elapsed s"
    }
    var status = "Ready"
        private set
    fun comparison(): String {
        if (reserved || busy || status.startsWith("ACC coolant") || status.startsWith("Native")) return detail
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
    private var detach: (() -> Unit)? = null
    private fun release() {
        detach?.invoke()
        detach = null
        handler.removeCallbacks(timeout)
        if (reserved) {
            reserved = false
            TorqueService.resumeAfterRecovery()
            DiagnosticLog.event("OBD_HANDOFF","step=bindings_resumed")
        }
    }
    fun stop(reason: String = "Stopped") {
        if (pending != null) { pending = null; status = reason; detail = "Torque retained"; return }
        val task = run
        if (task == null) {
            if (reserved) { status = reason; detail = "Returning to Torque"; release() }
            return
        }
        if (task.cancelled) return
        task.reason = reason
        task.cancelled = true
        status = "Closing"
        closer.execute { runCatching { task.link.close() } }
    }
    @android.annotation.SuppressLint("MissingPermission")
    fun start(c: Context, live: Boolean, coolant: Boolean = false, drive: Boolean = false) {
        require(!drive || live && !coolant)
        if (busy || reserved) return
        if (live && (TorqueRecoveryGate.paused || TorqueService.recovering() && !reserved ||
                QueenUpdateShutdown.isPreparing())) { status = "Update or recovery active"; return }
        val link: ObdTransport = if (!live) OfflineElm() else try {
            val addr = prefs(c).getString("address",null)
            val bt = c.getSystemService(BluetoothManager::class.java)?.adapter
            if (addr == null || bt == null || !bt.isEnabled) { status = "Check phone Bluetooth setup"; return }
            val device = bt.bondedDevices.singleOrNull { it.address == addr }
            if (device == null) { status = "Pair adapter on phone"; return }
            if (SharedRoadGps.rollingStationary() == false || (PidDataManager.process.readTrialFrame().kph ?: 0.0) > 0.0) { status = "Park to test"; return }
            BluetoothTransport(device,bt)
        } catch (_: SecurityException) { status = "Allow Nearby devices"; return }
        preferred = null
        if (!live) { launch(link,false,false); return }
        val app = c.applicationContext
        val binder = TorqueService.boundProcesses().firstOrNull { it.isBinderAlive }
        if (binder == null) { handoff(app,link,coolant,drive); return }
        val token = Any()
        pending = token
        stageAt = SystemClock.elapsedRealtime()
        status = "Checking Torque"
        detail = "Reading ECU protocol"
        metrics = ""
        handler.postDelayed({ if (pending === token) stop("Torque check timed out") },2500L)
        worker.execute {
            val protocol = runCatching {
                TorquePidSource.capture(org.prowl.torque.remote.ITorqueService.Stub.asInterface(binder))
            }.getOrNull()
            handler.post {
                if (pending === token) {
                    if (TorqueRecoveryGate.paused || TorqueService.recovering() || QueenUpdateShutdown.isPreparing() ||
                        SharedRoadGps.rollingStationary() == false || (PidDataManager.process.readTrialFrame().kph ?: 0.0) > 0.0)
                        stop("Handoff cancelled")
                    else {
                        pending = null
                        preferred = protocol
                        handoff(app,link,coolant,drive)
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun handoff(app: Context, link: ObdTransport, coolant: Boolean, drive: Boolean) {
        val address = prefs(app).getString("address",null)
        val binders = TorqueService.boundProcesses()
        val gate = TorqueHandoff(SystemClock.elapsedRealtime(),binders.isNotEmpty())
        var active = true
        var disconnected = false
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (!active || !reserved) return
                val signal = intent.action ?: return
                when (signal) {
                    BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                        val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                        if (device == null || device.address != address || ObdTrial.run != null) return
                        disconnected = true
                    }
                    "org.prowl.torque.OBD_DISCONNECTED" -> disconnected = true
                    "org.prowl.torque.OBD_CONNECTED" -> stop("Torque reconnected")
                    "org.prowl.torque.APP_QUITTING" -> Unit
                    else -> return
                }
                DiagnosticLog.event("OBD_HANDOFF","signal=$signal")
            }
        }
        val check = object : Runnable {
            override fun run() {
                if (!active || !reserved || ObdTrial.run != null) return
                val blocked = SharedRoadGps.rollingStationary() == false ||
                    QueenUpdateShutdown.isPreparing() || TorqueRecoveryGate.paused
                val dead = binders.isNotEmpty() && binders.none { it.isBinderAlive }
                when (gate.poll(SystemClock.elapsedRealtime(),dead || disconnected,blocked)) {
                    TorqueHandoff.Action.WAIT -> handler.postDelayed(this,250L)
                    TorqueHandoff.Action.OPEN -> {
                        DiagnosticLog.event("OBD_HANDOFF","step=connect disconnected=$disconnected processDead=$dead")
                        launch(link,true,coolant,drive)
                    }
                    TorqueHandoff.Action.ABORT -> {
                        val reason = if (blocked) "Handoff cancelled" else "Torque release unconfirmed"
                        DiagnosticLog.event("OBD_HANDOFF","step=abort reason=$reason")
                        stop(reason)
                    }
                    TorqueHandoff.Action.DONE -> Unit
                }
            }
        }
        try {
            ContextCompat.registerReceiver(app,receiver,IntentFilter().apply {
                addAction("org.prowl.torque.OBD_DISCONNECTED")
                addAction("org.prowl.torque.OBD_CONNECTED")
                addAction("org.prowl.torque.APP_QUITTING")
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            },ContextCompat.RECEIVER_EXPORTED)
            detach = {
                active = false
                handler.removeCallbacks(check)
                runCatching { app.unregisterReceiver(receiver) }
                Unit
            }
            reserved = true
            stageAt = SystemClock.elapsedRealtime()
            status = "Disconnecting Torque"
            detail = "Waiting for adapter"
            metrics = ""
            TorqueService().requestQuit(app)
            TorqueService.suspendForRecovery()
            DiagnosticLog.event("OBD_HANDOFF","step=quit_requested hadBinder=${binders.isNotEmpty()}")
            handler.postDelayed(check,250L)
        } catch (e: Exception) {
            release()
            status = "Torque disconnect failed"
            DiagnosticLog.event("OBD_HANDOFF","error=${e.javaClass.simpleName}")
        }
    }

    private fun launch(link: ObdTransport, live: Boolean, coolant: Boolean, drive: Boolean = false) {
        val task = Run(link,live,coolant,drive)
        run = task
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout,if (drive) 3780000L else if (live) 180000L else 35000L)
        stageAt = SystemClock.elapsedRealtime()
        status = if (live) "Connecting Bluetooth" else "Simulator"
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
        val mode = if (task.drive) "Native Drive" else if (task.coolant) "ACC coolant" else if (task.live) "Native" else "Simulator"
        var initialized = false
        var rpmNote = "RPM —"
        val start = SystemClock.elapsedRealtime()
        try {
            if (task.cancelled) return
            task.link.open()
            if (task.live) {
                DiagnosticLog.event("OBD_HANDOFF","step=socket_connected mode=$mode elapsedMs=${SystemClock.elapsedRealtime()-start}")
                handler.post { if (run === task && !task.cancelled) {
                    status = "Bluetooth OK"
                    detail = "Initializing adapter"
                } }
            }
            val reader = NativeObd(task.link,task.live,{ SystemClock.elapsedRealtime() },
                { command, reply -> DiagnosticLog.event("OBD_TRIAL_REPLY","cmd=$command response=$reply") },
                pause = { delay ->
                    Thread.sleep(delay)
                    if (task.cancelled || SharedRoadGps.rollingStationary() == false)
                        throw java.io.IOException("Vehicle moving")
                }, drive = task.drive, preferred = preferred,
                trace = { cmd,reply -> DiagnosticLog.event("OBD_TRIAL_ROUTE","cmd=$cmd response=$reply") }
            ) { cmd,elapsed,value ->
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
            if (task.live) {
                val waitAt = SystemClock.elapsedRealtime()
                val rpm = reader.awaitEngine { header,elapsed,_ ->
                    if (task.cancelled) throw java.io.IOException("Cancelled")
                    DiagnosticLog.event("OBD_ECU_PROBE","route=$header elapsedMs=$elapsed")
                    handler.post { if (run === task && !task.cancelled) {
                        stageAt = waitAt
                        status = "Waiting for ECU"
                        detail = "Bluetooth OK · ${reader.identity} ${reader.voltage}"
                        metrics = "$header · 0100 / RPM · 90 s limit"
                    } }
                }
                rpmNote = rpm?.let { "Native RPM ${it.toInt()}" } ?: "RPM unavailable"
                DiagnosticLog.event("OBD_ECU_READY","route=${reader.route} rpm=$rpm waitMs=${SystemClock.elapsedRealtime()-waitAt}")
                handler.post { if (run === task && !task.cancelled) {
                    stageAt = SystemClock.elapsedRealtime()
                    status = "ECU connected"
                    detail = "$rpmNote · ${reader.route}"
                    metrics = if (task.coolant) "Reading coolant" else "Checking vehicle speed"
                } }
            }
            if (task.coolant) {
                val c = reader.parkedCoolantC()
                result = String.format(Locale.US,"%.1f °F", c*1.8+32)
                handler.post { if (run === task && !task.cancelled) {
                    detail = "Engine coolant · ${c.toInt()} °C"
                    metrics = "$rpmNote · 0105 · ${reader.route}"
                } }
                return
            }
            val source: ObdSource = reader
            val deadline = SystemClock.elapsedRealtime() + if (task.drive) 3600000L else if (task.live) 30000L else 20000L
            var nextLog = 0L
            while (!task.cancelled && SystemClock.elapsedRealtime() < deadline) {
                val frame = PidDataManager.process.readTrialFrame(source)
                fun n(d: Double?) = d?.let { String.format(Locale.US,"%.0f",it) } ?: "—"
                val now = SystemClock.elapsedRealtime()
                if (task.drive && now >= nextLog) {
                    DiagnosticLog.event("OBD_DRIVE","route=${reader.route} polling=${reader.speedMode} frame=$frame valid=$valid requests=$count")
                    nextLog = now + 5000L
                }
                val line = if (task.drive) "${n(frame.rpm)} RPM · ${n(frame.kph?.times(0.621371))} mph · ${n(frame.load)}% load" else "${n(frame.rpm)} RPM · ${n(frame.kph)} km/h · ${n(frame.seconds)} s · ${n(frame.load)}%"
                val stats = "${n(frame.torque)} lb-ft · ${n(frame.hp)} HP · $valid/$count · ${total/count} ms"
                handler.post {
                    if (run === task && !task.cancelled) {
                        status = "$mode · Reading"
                        detail = line
                        metrics = if (task.drive) "${n(frame.torque)} lb-ft · ${n(frame.hp)} HP · P${reader.protocol} · ${reader.speedMode}"
                            else if (task.live) "${reader.route} · ${reader.speedMode} · $stats" else stats
                    }
                }
                Thread.sleep(if (task.live) 100L else 950L)
            }
        } catch (e: Exception) {
            result = when (e.message) {
                "ECU not responding", "Vehicle moving", "Speed unavailable", "No ECU speed reply", "No coolant reply" -> e.message.orEmpty()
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
                    if (result == "ECU not responding" && !task.cancelled) {
                        detail = "Bluetooth OK · Adapter ready"
                        metrics = "No valid 0100 or RPM response"
                    }
                    if ((result == "No ECU speed reply" || result == "No coolant reply") && !task.cancelled) {
                        detail = "ECU replied · $rpmNote"
                        metrics = if (task.coolant) "0105 · No valid coolant" else "010D · No valid speed"
                    }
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
