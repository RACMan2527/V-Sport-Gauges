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

/** One bounded read-only session. Main thread owns lease changes. Only live Native Drive contributes to trip data. */
internal object NativeConnection {
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val worker = Executors.newSingleThreadExecutor()
    private val closer = Executors.newSingleThreadExecutor()
    private class Run(val link: ObdTransport) {
        @Volatile var cancelled = false
        var reason = "Stopped"
    }
    private var run: Run? = null
    private var reconnect = false
    private var retryAt = 0L
    private var batteryOnly = false

    // Same main looper as BackgroundFuelService and the automatic retry callback.
    fun batteryMonitorOnly(idle: Boolean) {
        if (batteryOnly == idle) return
        batteryOnly = idle
        if (!native) return
        if (idle) {
            reconnect = false
            handler.removeCallbacks(timeout)
            stop("Battery monitor only")
        } else {
            retryAt = 0L
            if (run?.cancelled == true) reconnect = true
        }
    }
    private var waitUntil = 0L
    private var appContext: Context? = null
    private var trip = newTrip()
    private var tripEpoch = -1L
    private fun newTrip() = NativeTrip(reportGap = { DiagnosticLog.event("NATIVE_FUEL_GAP",it) })
    private var reopen: (() -> ObdTransport)? = null
    private var failures = 0
    // If the diagnostic route cannot be restored, reconnect to normal polling.
    // Wait for a clean reconnect and a cool-down before one automatic retry.
    private val ignitionRecovery = IgnitionRecovery()
    private var transmissionRouteBlocked = false
    private var fuelRouteBlocked = false
    val busy get() = run != null
    val native get() = NativeFeed.active
    private var stageAt = 0L
    private var status = "Ready"
    private var detail = ""
    private var metrics = ""
    private val timeout = Runnable { stop("Connection timeout") }
    fun attach(context: Context) {
        val app = context.applicationContext
        handler.post { appContext = app; restoreSource(app) }
    }
    fun ensureReading() {
        handler.post { appContext?.let { restoreSource(it) } }
    }
    fun progress(): String {
        if (!busy) return status
        return "$status · ${(SystemClock.elapsedRealtime()-stageAt).coerceAtLeast(0L)/1000L} s"
    }
    fun summary() = listOf(progress(),detail,metrics).filter { it.isNotBlank() }.joinToString("\n")
    private fun prefs(c: Context) = c.getSharedPreferences("obd_trial",0)
    fun adapter(c: Context) = prefs(c).getString("label",null) ?: "Choose adapter on phone"
    fun select(c: Context,address: String,label: String) {
        prefs(c).edit().putString("address",address).putString("label",label).apply()
        if (native) retry(c)
    }
    private fun stop(reason: String) {
        val task = run ?: return
        if (task.cancelled) return
        task.reason = reason
        task.cancelled = true
        status = "Closing"
        closer.execute { runCatching { task.link.close() } }
    }
    fun retry(c: Context) {
        if (!native) return
        ignitionRecovery.reset()
        if (busy) {
            reconnect = true
            stop("Reconnecting")
            return
        }
        retryAt = 0L
        restoreSource(c)
    }
    @android.annotation.SuppressLint("MissingPermission")
    fun restoreSource(c: Context) {
        if (!native || batteryOnly || busy || QueenUpdateShutdown.isPreparing() ||
            SourceCatalog.process.definitions == null || SourceCatalog.process.gmCandidates == null ||
            SystemClock.elapsedRealtime() < retryAt) return
        retryAt = SystemClock.elapsedRealtime()+30000L
        appContext = c.applicationContext
        detail = ""
        metrics = ""
        val link = try {
            val addr = prefs(c).getString("address",null)
            val bt = c.getSystemService(BluetoothManager::class.java)?.adapter
            if (addr == null) { status = "Choose paired adapter on phone"; return }
            if (bt == null || !bt.isEnabled) { status = "Enable Bluetooth"; return }
            val device = bt.bondedDevices.singleOrNull { it.address == addr }
            if (device == null) { status = "Pair adapter on phone"; return }
            reopen = { BluetoothTransport(device,bt) }
            BluetoothTransport(device,bt)
        } catch (_: SecurityException) { status = "Allow Nearby devices"; return }
        failures = 0
        if (tripEpoch != NativeFeed.epoch) {
            trip = newTrip()
            tripEpoch = NativeFeed.epoch
        }
        launch(link)
    }
    private fun launch(link: ObdTransport) {
        NativeFeed.ignition = null
        NativeFeed.standby = false
        val task = Run(link)
        run = task
        handler.removeCallbacks(timeout)
        handler.postDelayed(timeout,180000L)
        stageAt = SystemClock.elapsedRealtime()
        val delay = maxOf(waitUntil-stageAt,failures*2000L)
        status = if (delay > 0L) "Waiting for adapter" else "Connecting Bluetooth"
        metrics = ""
        detail = adapter(requireNotNull(appContext))
        worker.execute {
            if (delay > 0L) Thread.sleep(delay)
            execute(task)
        }
    }
    private fun execute(task: Run) {
        var result = "Complete"
        val samples = mutableMapOf<String, MutableList<Long>>()
        val accepted = mutableMapOf<String,Int>()
        val totals = mutableMapOf<String,Int>()
        var count = 0
        var valid = 0
        var total = 0L
        var peak = 0L
        var pollingAt = 0L
        val averages = NativeFuelAverages.process
        NativeSource.pollingHealth = null
        averages.breakCoverage()
        var received = 0
        var requests = 0
        var responseMs = 0L
        var windowAt = 0L
        var windowValues = 0
        val mode = "Native OBD"
        var initialized = false
        var rpmNote = "RPM —"
        var lastIgnitionTrace: String? = null
        var lastFrameRpm: Double? = null
        val start = SystemClock.elapsedRealtime()
        try {
            if (task.cancelled) return
            task.link.open()
            kotlin.run {
                DiagnosticLog.event("OBD_HANDOFF","step=socket_connected mode=$mode elapsedMs=${SystemClock.elapsedRealtime()-start}")
                handler.post { if (run === task && !task.cancelled) {
                    status = "Bluetooth OK"
                    detail = "Initializing adapter"
                } }
            }
            PidValidator.resetMetadata()
            PidValidator.loadMetadataAsync(NativeSource.client())
            val reader = NativeObd(task.link,true,{ SystemClock.elapsedRealtime() },
                { command, reply -> DiagnosticLog.event("NATIVE_REPLY","cmd=$command response=$reply") },
                pause = { delay ->
                    Thread.sleep(delay)
                    if (task.cancelled) throw java.io.IOException("Cancelled")
                }, drive = true, plan = { SourceCatalog.process.nativePlan },
                demand = { PidDataManager.process.activeGaugePids() },
                gm = SourceCatalog.process.gmCandidates?.let { GmAcquisition(it, !transmissionRouteBlocked, !fuelRouteBlocked) },
                trace = { cmd,reply -> DiagnosticLog.event("NATIVE_ROUTE","cmd=$cmd response=$reply") }
            ) { cmd,elapsed,value ->
                totals[cmd] = (totals[cmd] ?: 0)+1
                samples.getOrPut(cmd) { mutableListOf() }.apply { if (size < 4096) add(elapsed) }
                if (value != null) accepted[cmd] = (accepted[cmd] ?: 0)+1
                count++; total += elapsed; peak = maxOf(peak,elapsed)
                if (value != null) valid++
                if (pollingAt > 0L) {
                    val now = SystemClock.elapsedRealtime()
                    val values = when {
                        value==null -> 0
                        cmd.startsWith("01") -> cmd.length/2-1
                        cmd.startsWith("22") -> (cmd.length-2)/4
                        else -> 1
                    }
                    received += values
                    windowValues += values
                    requests++
                    responseMs += elapsed
                    NativeSource.meanResponseMs = responseMs.toDouble()/requests
                    NativeSource.reads = received*1000.0/(now-pollingAt).coerceAtLeast(1L)
                    if (now-windowAt >= 1000L) {
                        NativeSource.rate = maxOf(NativeSource.rate,windowValues*1000.0/(now-windowAt))
                        windowAt = now
                        windowValues = 0
                    }
                }
                if (count <= 14 || count % 50 == 0)
                    DiagnosticLog.event("NATIVE_PID","mode=$mode cmd=$cmd ms=$elapsed value=$value")
            }
            if (task.cancelled) return
            fun updateIgnition(frame: ObdFrame?, force: Boolean = false) {
                if (!task.cancelled && ignitionRecovery.allowed(SystemClock.elapsedRealtime())) {
                    try {
                        val power = reader.sampleIgnition(force)
                        if (!task.cancelled) {
                            NativeFeed.ignition = power
                            if (frame == null) return
                            val rpmState = frame.rpm?.let { if (it > 300.0) "running" else if (it == 0.0) "zero" else "cranking" } ?: "missing"
                            val identity = "${power?.display ?: "Unavailable"}:$rpmState"
                            if (identity != lastIgnitionTrace) {
                                DiagnosticLog.event("NATIVE_IGNITION_TRANSITION",
                                    "ignition=${power?.display ?: "Unavailable"} rpm=${frame.rpm} runtime=${frame.seconds} powerToken=${power?.at} rpmToken=${frame.sampledAt["010C"]}")
                                lastIgnitionTrace = identity
                            }
                        }
                    } catch (e: com.aatorque.stats.obd.GmRoute.RestoreException) {
                        ignitionRecovery.failed(SystemClock.elapsedRealtime())
                        NativeFeed.ignition = null
                        throw e
                    }
                } else NativeFeed.ignition = null
            }
            reader.initialize()
            initialized = true
            kotlin.run {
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
                // The dedicated BCM route does not depend on a Mode 01 responder.
                updateIgnition(null)
                rpmNote = rpm?.let { "Native RPM ${it.toInt()}" } ?: "RPM unavailable"
                DiagnosticLog.event("OBD_ECU_READY","route=${reader.route} rpm=$rpm waitMs=${SystemClock.elapsedRealtime()-waitAt}")
                handler.post { if (run === task && !task.cancelled) {
                    stageAt = SystemClock.elapsedRealtime()
                    status = "ECU connected"
                    detail = "$rpmNote · ${reader.route}"
                    metrics = "Reading vehicle data"
                } }
            }
            // Pair the two clocks at publication, not once at Bluetooth connect.
            fun stamped(sample: ObdFrame): NativeFeed.Frame {
                val elapsed = SystemClock.elapsedRealtime()
                return NativeFeed.Frame(sample,elapsed,System.currentTimeMillis())
            }
            val rules = AcquisitionRules(requireNotNull(appContext).assets.open("pids/acquisition.psv").bufferedReader().use { it.readText() })
            val rates = NativeRates(rules)
            NativeRates.reset()
            BundleStatus.current=BundleStatus.Snapshot()
            reader.cancelled = { task.cancelled }
            reader.ignitionAllowed = { ignitionRecovery.allowed(SystemClock.elapsedRealtime()) }
            reader.ignitionFailed = { ignitionRecovery.failed(SystemClock.elapsedRealtime()) }
            reader.fuelPreview = { ecu,maf ->
                if (!task.cancelled) AcquisitionStatus.preview = AcquisitionStatus.FuelInputs(ecu,maf)
            }
            val context=requireNotNull(appContext)
            val adapterAddress=prefs(context).getString("address",null)
            val calibration=context.getSharedPreferences("native_bundle_profile",Context.MODE_PRIVATE)
            if (!adapterAddress.isNullOrBlank()) {
                reader.loadBundleProfile={ scope ->
                    if (calibration.getString("scope",null)=="$adapterAddress|$scope")
                        calibration.getString("measurements",null) else null
                }
                reader.saveBundleProfile={ scope,measurements ->
                    if (!task.cancelled && prefs(context).getString("address",null)==adapterAddress)
                        calibration.edit().putString("scope","$adapterAddress|$scope")
                            .putString("measurements",measurements).apply()
                }
            }
            reader.rules = rules
            reader.rates = rates
            fun deliver(plan: DashboardAssociations, completed: NativeFeed.Frame, partial: Boolean) {
                val old = NativeSource.batch
                if (task.cancelled || (partial && old == null)) return
                val updated = SourceBatch(plan,completed,old,partial)
                NativeSource.batch = updated
                PidDataManager.process.nativePublished(updated.changes(old))
            }
            reader.publish = { plan, sample ->
                if (!task.cancelled && plan === SourceCatalog.process.nativePlan) {
                    deliver(plan, stamped(sample),true)
                }
            }
            val counters = trip
            counters.gap()
            NativeSource.protocol = reader.protocol
            NativeSource.rate = 0.0
            NativeSource.errors = 0
            NativeSource.reads = null
            NativeSource.meanResponseMs = null
            NativeSource.batchCycleMs = null
            pollingAt = SystemClock.elapsedRealtime()
            windowAt = pollingAt
            var frames = 0
            var silentRounds = 0
            var lastRunning = SystemClock.elapsedRealtime()
            var nextLog = 0L
            var previousPlan: DashboardAssociations? = null
            var standbyAt = 0L
            fun parkedFrame(rpm: Double?, at: Long = SystemClock.elapsedRealtime()) {
                val sample = ObdFrame(rpm,null,sampledAt=if (rpm == null) emptyMap()
                    else mapOf("010C" to at))
                val parked = stamped(sample)
                AcquisitionStatus.preview = null
                NativeFeed.frame = parked
                deliver(requireNotNull(SourceCatalog.process.nativePlan),parked,false)
            }
            fun keepAlive() {
                handler.post { if (run === task && !task.cancelled) {
                    handler.removeCallbacks(timeout)
                    handler.postDelayed(timeout,180000L)
                } }
            }
            while (!task.cancelled) {
                if (NativeFeed.standby) {
                    PidPerformance.stop("Engine off")
                    Thread.sleep(1000L)
                    if (task.cancelled) break
                    updateIgnition(null)
                    val rpm = reader.wakeRpm()
                    if (task.cancelled) break
                    val wakeAt = SystemClock.elapsedRealtime()
                    if (SourceIgnition.standby(NativeFeed.ignition,wakeAt,rpm,null)) {
                        parkedFrame(rpm)
                        if (wakeAt-lastRunning > 300000L) {
                            result = "Engine idle timeout"
                            break
                        }
                        if (wakeAt >= nextLog) { keepAlive(); nextLog = wakeAt + 5000L }
                        continue
                    }
                    NativeFeed.standby = false
                    reader.resumeAfterOff()
                    pollingAt += wakeAt-standbyAt
                    windowAt = wakeAt
                    windowValues = 0
                    lastRunning = wakeAt
                    silentRounds = 0
                    DiagnosticLog.event("NATIVE_STANDBY","state=resumed rpm=$rpm ignition=${NativeFeed.ignition?.byte}")
                }
                val began = SystemClock.elapsedRealtime()
                if (PidPerformance.run!=null && AplStatus.state()==AplRecorder.State.RECORDING) PidPerformance.stop("APL recording")
                val validBefore = valid
                var frame = try { reader.read() }
                catch (e: GmAcquisition.FuelRouteRestoreException) {
                    fuelRouteBlocked = true
                    DiagnosticLog.event("NATIVE_ROUTE","Fuel route restore failed, reconnecting on Auto")
                    throw e
                } catch (e: com.aatorque.stats.obd.GmRoute.RestoreException) {
                    transmissionRouteBlocked = true
                    DiagnosticLog.event("NATIVE_ROUTE","Transmission route restore failed, reconnecting on Auto")
                    throw e
                }
                fun n(d: Double?) = d?.let { String.format(Locale.US,"%.0f",it) } ?: "—"
                val now = SystemClock.elapsedRealtime()
                if (!task.cancelled) {
                    // Check the BCM promptly on loss of RPM. Do not let shutdown
                    // responses become driving faults before the scheduled BCM read.
                    val stopped = (frame.rpm ?: 0.0) == 0.0 && (frame.kph ?: 0.0) == 0.0
                    if (stopped) updateIgnition(frame, (lastFrameRpm ?: 0.0) > 0.0)
                    if (task.cancelled) break
                    if (SourceIgnition.standby(NativeFeed.ignition,SystemClock.elapsedRealtime(),frame.rpm,frame.kph)) {
                        NativeFeed.standby = true
                        standbyAt = now
                        lastFrameRpm = frame.rpm
                        counters.parked(now)
                        averages.breakCoverage()
                        parkedFrame(frame.rpm,frame.sampledAt["010C"] ?: now)
                        keepAlive()
                        DiagnosticLog.event("NATIVE_STANDBY","state=off rpm=${frame.rpm} errors=${NativeSource.errors} excluded=${reader.invalidReplies+reader.missingReplies}")
                        continue
                    }
                    val failuresThisRound = reader.invalidReplies + reader.missingReplies
                    if (failuresThisRound > 0 && !reader.testing) {
                        NativeSource.errors += failuresThisRound
                        SessionDeliveryHistory.process.acquisition(reader.invalidReplies,reader.missingReplies)
                    }
                    // Count successful live replies during read(), excluding cache reuse and ignition.
                    silentRounds = if (valid == validBefore && !reader.testResponseOk) silentRounds + 1 else 0
                    if (silentRounds >= 3) throw java.io.IOException("ECU data lost")
                    val plan = requireNotNull(SourceCatalog.process.nativePlan)
                    NativeSource.batchCycleMs = now-began
                    lastFrameRpm = frame.rpm
                    frame = counters.observe(frame,now,plan.rate?.request)
                    if ((frame.rpm ?: 0.0) in 301.0..7000.0)
                        averages.observe(frame.ecuFuelRate,frame.mafFuelRate,now)
                    else averages.breakCoverage()
                    val completed = stamped(frame)
                    NativeFeed.frame = completed
                    AcquisitionStatus.preview = null
                    deliver(plan,completed,reader.testing)
                    if (!reader.testing) rates.tick(now,(frame.rpm ?: 0.0)>300.0)
                    if ((frame.rpm ?: 0.0) > 300 || (frame.kph ?: 0.0) > 0) lastRunning = now
                    // Key-on/ACC/propulsion still expects PID delivery, even at zero RPM.
                    if (now - lastRunning > 300000L && NativeFeed.freshIgnition(SystemClock.elapsedRealtime())?.expectsPids != true) {
                        result = "Engine idle timeout"
                        break
                    }
                    frames++
                    NativeSource.pollingHealth = PollingEffectivenessMonitor.AcquisitionCounters(
                        pollingAt,requests.toLong(),NativeSource.errors.toLong(),frames.toLong(),
                        reader.schedulerDeferred.toLong(),reader.expiredSamples.toLong(),counters.gapCount)
                }
                val plan = SourceCatalog.process.nativePlan
                if (plan != null && plan !== previousPlan) {
                    previousPlan = plan
                    DiagnosticLog.event("NATIVE_ASSOCIATIONS",plan.summary+" "+plan.report)
                }
                if (now >= nextLog) {
                    keepAlive()
                    DiagnosticLog.event("OBD_DRIVE","route=${reader.route} polling=${reader.speedMode} cycleMs=${now-began} ${reader.pollingStats} frames=$frames valid=$valid requests=$count errors=${NativeSource.errors} frame=$frame")
                    DiagnosticLog.event("NATIVE_TRIP",counters.summary)
                    val measured=NativeRates.latest
                    DiagnosticLog.event("NATIVE_ACQUISITION","${measured.copy(physical=emptyList())} history=${SessionDeliveryHistory.process.snapshot()} testing=${reader.testing}")
                    if (!reader.testing) measured.physical.chunked(5).forEach { rows ->
                        DiagnosticLog.event("NATIVE_DELIVERY",rows.joinToString(" ") { row ->
                            "${row.command}(${row.name}) ok=${row.replies} failed=${row.failures} intervalMs=${row.interval} medianReplyMs=${row.response} ageMs=${row.age} targetHz=${row.targetHz} status=${row.status}"
                        })
                    }
                    nextLog = now + 5000L
                }
                val line = "${n(frame.rpm)} RPM · ${n(frame.kph?.times(0.621371))} mph · ${n(frame.load)}% load"
                handler.post {
                    if (run === task && !task.cancelled) {
                        if (NativeFeed.frame != null) {
                            if (frames >= 20) failures = 0
                        }
                        status = if (NativeFeed.frame == null) "Native · Waiting" else "$mode · Reading"
                        detail = line
                        metrics = "P${reader.protocol} · ${plan?.summary ?: reader.speedMode} · GM ${frame.enhanced.size}/${plan?.gmDemand?.size ?: 0}"
                    }
                }
                if ((frame.rpm ?: 0.0) > 0.0 || (frame.kph ?: 0.0) > 0.0) updateIgnition(frame)

            }
        } catch (e: Exception) {
            result = when (e.message) {
                "ECU not responding", "ECU data lost" -> e.message.orEmpty()
                else -> if (count == 0) "Check adapter" else "Read interrupted"
            }
            DiagnosticLog.event("NATIVE_ERROR","mode=$mode type=${e.javaClass.simpleName} count=$count")
        } finally {
            PidPerformance.stop("Disconnected")
            val endedAt = SystemClock.elapsedRealtime()
            averages.breakCoverage()
            NativeSource.pollingHealth = null
            val expectedOff = NativeFeed.standby || (NativeFeed.ignition?.let { it.fresh(endedAt) && it.expectsPids == false } == true &&
                lastFrameRpm == 0.0)
            NativeFeed.standby = false
            if (!expectedOff) trip.acquisitionGap(endedAt,"connection_ended:$result") else trip.gap()
            NativeRates.reset()
            BundleStatus.current=BundleStatus.Snapshot()
            AcquisitionStatus.preview = null
            NativeSource.batch = null
            NativeSource.batchCycleMs = null
            if (initialized && !task.cancelled) runCatching { task.link.exchange("ATD",1000L) }
            runCatching { task.link.close() }
            val elapsedMs = SystemClock.elapsedRealtime()-start
            handler.post {
                if (run === task) {
                    run = null
                    NativeFeed.frame = null
                    NativeFeed.ignition = null
                    val factory = reopen
                    handler.removeCallbacks(timeout)
                    if (batteryOnly) {
                        reconnect = false
                        retryAt = 0L
                        status = "Battery monitor only"
                        return@post
                    }
                    if (reconnect) {
                        reconnect = false
                        retry(requireNotNull(appContext))
                        return@post
                    }
                    if (!expectedOff && result != "Engine idle timeout" && !task.cancelled && failures < 3 && factory != null &&
                        !QueenUpdateShutdown.isPreparing()) {
                        failures++
                        SessionDeliveryHistory.process.recoveryAttempt("native",result)
                        DiagnosticLog.event("OBD_RETRY","attempt=$failures reason=$result")
                        launch(factory())
                        return@post
                    }
                    // Off is an expected absence, not a recovery failure. Continue bounded
                    // screening so a later Run/start is never locked out.
                    retryAt = SystemClock.elapsedRealtime() + (if (expectedOff) 5000L else 60000L)
                    if (expectedOff) DiagnosticLog.event("NATIVE_END_REASON","expected_ignition_off=true")
                    status = "$mode · "+if (task.cancelled) task.reason else result
                    if (result == "ECU not responding" && !task.cancelled) {
                        detail = "Bluetooth OK · Adapter ready"
                        metrics = "No valid 0100 or RPM response"
                    }
                    samples.forEach { (cmd, times) ->
                        val sorted = times.sorted()
                        DiagnosticLog.event("NATIVE_SUMMARY","mode=$mode cmd=$cmd valid=${accepted[cmd] ?: 0} requests=${totals[cmd]} timedSamples=${times.size} p50Ms=${sorted[(times.size-1)/2]} p95Ms=${sorted[(times.size*95-1)/100]} maxMs=${sorted.last()}")
                    }
                    DiagnosticLog.event("NATIVE_END","status=$status valid=$valid requests=$count totalMs=$total peakMs=$peak elapsedMs=$elapsedMs")
                }
            }
        }
    }
}

internal class IgnitionRecovery {
    private var failures = 0
    private var blockedUntil = 0L
    @Synchronized fun allowed(now: Long) = now >= blockedUntil
    @Synchronized fun failed(now: Long) {
        failures++
        blockedUntil = if (failures == 1) now + 60000L else Long.MAX_VALUE
    }
    @Synchronized fun reset() { failures = 0; blockedUntil = 0L }
}
