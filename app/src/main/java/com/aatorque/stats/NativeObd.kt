package com.aatorque.stats

import com.aatorque.stats.obd.ObdTransport
import java.io.IOException
import com.aatorque.stats.obd.SupportedPages

/** Physical values in native units. Scheduled samples retain their original token and expire at the existing validity limit. */
internal data class ObdFrame(val rpm: Double?, val kph: Double?, val seconds: Double? = null,
    val load: Double? = null, val torque: Double? = null, val hp: Double? = null,
    val extra: Map<String,Double> = emptyMap(),
    val enhanced: Map<String,Double> = emptyMap(),
    val sampledAt: Map<String,Long> = emptyMap(),
    val sessionAt: Map<String,Long> = emptyMap(),
    val trip: Map<String,Double> = emptyMap(),
    val fuelRate: NativeFuelRate.Sample? = null,
    val fuelGapCause: String? = null,
    val ecuFuelRate: NativeFuelRate.Sample? = null,
    val mafFuelRate: NativeFuelRate.Sample? = null)

internal interface ObdSource { fun read(): ObdFrame }

internal class NativeObd(private val link: ObdTransport, private val live: Boolean,
    private val clock: () -> Long,
    private val rejected: (String,String) -> Unit = { _,_ -> },
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
    private val drive: Boolean = false,
    private val demand: () -> Set<String> = { emptySet() },
    private val plan: () -> DashboardAssociations? = { null },
    private val preferred: Int? = null,
    private val trace: (String,String) -> Unit = { _,_ -> },
    private val gm: GmAcquisition? = null,
    private val report: (String, Long, Double?) -> Unit) : ObdSource {
    data class Pid private constructor(val command: String, val bytes: Int) {
        companion object {
            val SUPPORTED = Pid("0100",4)
            val COOLANT = Pid("0105",1)
            val SPEED = Pid("010D",1)
            val RPM = Pid("010C",2)
            val RUNTIME = Pid("011F",2)
            val LOAD = Pid("0104",1)
            val TIMING = Pid("010E",1)
            val PEDAL = Pid("0149",1)
            val THROTTLE = Pid("0111",1)
            val FUEL = Pid("012F",1)
            val MAF = Pid("0110",2)
            val INTAKE = Pid("010F",1)
            val AMBIENT = Pid("0146",1)
            val OIL_TEMP = Pid("015C",1)
            val ACTUAL = Pid("0162",1)
            val REFERENCE = Pid("0163",2)
            val FRICTION = Pid("018E",1)
            private val reserved = mapOf(
                "engine.coolant" to COOLANT,
                "vehicle.speed" to SPEED,
                "engine.rpm" to RPM,
                "engine.runtime" to RUNTIME,
                "engine.load" to LOAD,
                "engine.timing" to TIMING,
                "engine.pedal_d" to PEDAL,
                "engine.throttle" to THROTTLE,
                "fuel.level" to FUEL,
                "engine.maf" to MAF,
                "engine.intake_temp" to INTAKE,
                "vehicle.ambient_temp" to AMBIENT,
                "engine.oil_temp" to OIL_TEMP,
                "engine.actual_torque_percent" to ACTUAL,
                "engine.reference_torque" to REFERENCE,
                "engine.friction_torque_percent" to FRICTION
            )
            fun values() = reserved.values + SUPPORTED

            // Existing dashboard identities retain their wire format. New Mode 01
            // definitions need no Kotlin entry. Support bitmaps belong to discovery.
            fun from(signal: UniversalPidCatalog.Signal): Pid? {
                if (signal.kind != UniversalPidCatalog.Kind.STANDARD) return null
                val pid = Pid(signal.request,signal.bytes ?: return null)
                if (pid.command.takeLast(2).toInt(16) % 32 == 0) return null
                val fixed = reserved[signal.id]
                if (fixed != null) return fixed.takeIf { it == pid }
                return pid.takeUnless { candidate -> reserved.values.any { it.command == candidate.command } }
            }
        }
    }

    companion object {
        fun order(preferred: Int?) = (listOfNotNull(preferred?.takeIf { it in 1..9 }) +
            listOf(7,0,6,8,9,5,4,3,2,1)).distinct()

        // Strip a single-frame CAN envelope only after checking the responder and PCI.
        fun payload(line: String, size: Int, expected: String? = null): String? {
            val s = line.trim().replace(" ","").uppercase()
            if (s.any { it !in "0123456789ABCDEF" }) return null
            if (expected == "" && s.length == size*2) return s
            val id = when {
                expected != null -> expected.takeIf { it.isNotEmpty() } ?: return null
                s.startsWith("7E8") -> "7E8"
                else -> "18DAF110"
            }
            val prefix = id+"0"+size
            val end = prefix.length + size*2
            if (!s.startsWith(prefix) || s.length !in end..(id.length+16) || (s.length-end)%2 != 0) return null
            return s.substring(prefix.length,end)
        }

        fun decode(pid: Pid, reply: String, expected: String? = null,
                   signal: UniversalPidCatalog.Signal? = null): Double? {
            val values = reply.replace("SEARCHING...", "").lineSequence().mapNotNull { line ->
                val bytes = payload(line,2+pid.bytes,expected) ?: return@mapNotNull null
                if (!bytes.startsWith("41"+pid.command.takeLast(2))) return@mapNotNull null
                if (signal != null) return@mapNotNull signal.decode(IntArray(pid.bytes) {
                    bytes.substring(4+2*it,6+2*it).toInt(16)
                })
                // Discovery and standalone tests can run before catalog initialization.
                val raw = bytes.substring(4).toLong(16)
                when (pid) {
                    Pid.COOLANT, Pid.AMBIENT, Pid.INTAKE, Pid.OIL_TEMP -> raw - 40.0
                    Pid.TIMING -> raw / 2.0 - 64.0
                    Pid.MAF -> raw / 100.0
                    Pid.RPM -> raw / 4.0
                    Pid.LOAD, Pid.THROTTLE, Pid.PEDAL, Pid.FUEL -> raw * 100.0 / 255
                    Pid.ACTUAL, Pid.FRICTION -> (raw - 125).toDouble().takeIf { raw <= 250L }
                    Pid.REFERENCE -> raw.toDouble().takeIf { raw in 1L..65534L }
                    Pid.SUPPORTED, Pid.SPEED, Pid.RUNTIME -> raw.toDouble()
                    else -> null
                }
            }.distinct().toList()
            return values.singleOrNull()
        }
    }

    private var schedule = NativeSchedule()
    private val fuelSelector = NativeFuelRate.Selector()
    var fuelPreview: ((NativeFuelRate.Sample?, NativeFuelRate.Sample?) -> Unit)? = null
    // Each fuel method has its own dedicated due slot and bounded backoff.
    val schedulerDeferred get() = schedule.deferred
    val expiredSamples get() = schedule.expired
    val pollingStats get() = "schedulerDeferred=${schedule.deferred} reused=${schedule.reused} expired=${schedule.expired}"
    private var sessionCatalog: UniversalPidCatalog? = null
    private val sessionTimes = mutableMapOf<String,Long>()
    private val sessionValues = mutableMapOf<Pid,Double>()
    private val retryRound = mutableMapOf<Pid,Int>()
    private var rounds = 0
    private var initialized = false
    var route = "Default"
        private set
    var identity = ""
        private set
    var voltage = ""
        private set
    var protocol = 0
        private set
    private var responder: String? = null
    // Header mode can be ready before the engine ECU wakes up.
    private var extendedPending = false
    private val gmHeadersReady get() = protocol == 7 && (extendedPending || !responder.isNullOrBlank())
    private var ready = false
    private var firstPage: Long? = null

    /** One bounded capability inventory per connection. Never gate polling on partial evidence. */
    fun discover(cancelled: () -> Boolean): SupportedPages {
        check(live && ready)
        val deadline = clock()+3000L
        return SupportedPages.discover(firstPage) { cmd ->
            val left = deadline-clock()
            if (cancelled() || left <= 0L) null else try {
                send(cmd,minOf(left,900L))
            } catch (_: com.aatorque.stats.obd.AdapterTimeoutException) { null }
        }
    }
    private val learned = mutableSetOf<String>()
    private val disabled = mutableSetOf<String>()
    private var batch = false
    private val failedPackets = mutableSetOf<String>()
    var rules: AcquisitionRules? = null
    var publish: ((DashboardAssociations,ObdFrame) -> Unit)? = null
    var rates: NativeRates? = null
    private var measuredPlan: DashboardAssociations? = null
    private var targets = emptyList<ProbeTarget>()
    private var testTargets = emptyList<ProbeTarget>()
    var performanceLog: (String) -> Unit = { DiagnosticLog.event("PID_PERFORMANCE",it) }
    var testing = false
        private set
    var testResponseOk=false
        private set
    var cancelled: () -> Boolean = { false }
    var ignitionAllowed: () -> Boolean = { true }
    var ignitionFailed: () -> Unit = {}
    private var lastPerformance = 0L
    private var budget = 80L
    private var previousRound = 500L
    private var previousVisible = emptySet<String>()
    private val costs = mutableMapOf<String,Double>()
    val speedMode get() = when {
        batch -> "Batch"
        learned.isNotEmpty() -> "Counted"
        else -> "Standard"
    }

    // Count failed physical attempts before data fans out to consumers. Keep
    // them provisional until the round's ignition/RPM evidence is available.
    var invalidReplies = 0
        private set
    var missingReplies = 0
        private set
    private var lastReply: String? = null
    private fun recordAttempt(command: String, elapsed: Long, value: Double?) {
        val missingBefore = missingReplies
        if (value == null) {
            val raw = lastReply.orEmpty().trim().uppercase().replace(" ","")
            if (raw.isEmpty() || raw == "NODATA" || raw == "TIMEOUT" || raw == "STOPPED" ||
                raw == "UNABLETOCONNECT" || raw == "CANERROR") missingReplies++ else invalidReplies++
        }
        if (!testing) rates?.meter?.attempt(command,clock(),elapsed,when {
            value!=null -> null
            missingReplies>missingBefore -> "Missing"
            else -> "Invalid"
        })
        lastReply = null
        report(command,elapsed,value)
    }

    private fun send(cmd: String, wait: Long = 2000L, traceSetup: Boolean = true): String {
        val dataCommand = !cmd.startsWith("AT")
        if (dataCommand) lastReply = null
        val sent = clock()
        val reply = try { link.exchange(cmd,wait) }
        catch (e: IOException) { trace(cmd,e.javaClass.simpleName); throw e }
        if (dataCommand) lastReply = reply
        val elapsed = (clock()-sent).toDouble()
        val key = if (cmd.startsWith("01") && cmd.length%2==1 && cmd.endsWith("1")) cmd.dropLast(1) else cmd
        costs[key] = costs[key]?.let { it*0.8 + elapsed*0.2 } ?: elapsed
        if ((cmd.startsWith("AT") && (traceSetup || reply.trim() != "OK")) || !ready || rounds <= 2)
            trace(cmd,reply.take(192).replace('\r',' ').replace('\n',' '))
        return reply
    }
    private fun ok(cmd: String) = send(cmd).lineSequence().any { it.trim() == "OK" }
    private fun info(cmd: String): String = try {
        send(cmd).lineSequence().map { it.trim() }.firstOrNull {
            it.isNotEmpty() && it != cmd && it != "?" && it != "OK"
        }?.take(48).orEmpty()
    } catch (_: com.aatorque.stats.obd.AdapterTimeoutException) { "" }

    fun initialize() {
        if (!live) {
            for (cmd in listOf("ATE0","ATL0","ATH1","ATTP6")) check(ok(cmd))
        } else {
            pause(3000L)
            send("ATZ",6000)
            for (cmd in listOf("ATE0","ATL0","ATS0","ATH0","ATAT1"))
                if (!ok(cmd)) throw IOException("Setup failed: $cmd")
            identity = info("ATI")
            voltage = info("ATRV")
            pause(1000L)
        }
        initialized = true
    }

    private fun probe(pid: Pid, wait: Long, id: String?, command: String = pid.command,
                      signal: UniversalPidCatalog.Signal? = null): Pair<String,Double?> {
        if (wait <= 0) return "" to null
        val started = clock()
        val reply = try { send(command,wait) }
        catch (_: com.aatorque.stats.obd.AdapterTimeoutException) { "" }
        val decoded = decode(pid,reply,id,signal) ?: if (id == "") decode(pid,reply,null,signal) else null
        recordAttempt(command,clock()-started,decoded)
        return reply to decoded
    }

    // Learn the engine source only from a matching, decodable Mode 01 frame.
    // Never select a BCM/TCM or choose between conflicting engine replies.
    private fun engineReply(pid: Pid, raw: String, signal: UniversalPidCatalog.Signal? = null): Pair<String,Double>? {
        val ids = raw.lineSequence().map { it.replace(" ","").trim().uppercase().take(8) }
            .filter { it == "18DAF110" || it == "18DAF111" }.distinct()
        return ids.mapNotNull { id -> decode(pid,raw,id,signal)?.let { id to it } }.singleOrNull()
    }

    // Follow the reader's search order, preserving automatic addressing on every attempt.
    fun awaitEngine(progress: (String, Long, Double?) -> Unit): Double? {
        check(initialized)
        val start = clock()
        val options = order(preferred)
        fun remaining() = 90000L-(clock()-start)
        for (attempt in 0 until 45) {
            if (remaining() <= 0L) break
            val p = options[attempt % options.size]
            route = if (p == 0) "Auto" else "Protocol $p"
            progress(route,clock()-start,null)
            try {
                if (attempt > 0) { info("ATPC"); ok("ATH0") }
                // Try Protocol avoids making the forced CAN choice the adapter's default.
                val selected = if (p == 0) ok("ATSP0") else ok("ATTP$p") || ok("ATSP$p")
                if (selected) {
                    val wait = if (p == 0) 15000L else if (attempt == 0) 10000L else 4500L
                    val initial = probe(Pid.SUPPORTED,minOf(remaining(),wait),"")
                    val bitmap = initial.second
                    val rpm = probe(Pid.RPM,minOf(remaining(),2500L),"").second
                    if (bitmap != null || rpm != null) {
                        val code = info("ATDPN").uppercase().removePrefix("A").toIntOrNull(16)
                        val description = info("ATDP")
                        protocol = code?.takeIf { it in 1..9 } ?: p
                        responder = ""
                        extendedPending = false
                        var verifiedRpm = rpm
                        if (protocol in 6..9 && ok("ATH1")) {
                            val raw = probe(Pid.RPM,minOf(remaining(),2500L),null).first
                            if (protocol == 7) {
                                val engine = engineReply(Pid.RPM,raw)
                                responder = engine?.first
                                extendedPending = engine == null
                                verifiedRpm = engine?.second ?: rpm
                            } else {
                                val ids = raw.lineSequence().map { it.replace(" ","").trim().uppercase() }
                                    .filter { it.startsWith("18DAF1") && it.length >= 8 }
                                    .map { it.take(8) }.filter { decode(Pid.RPM,raw,it) != null }.distinct().toList()
                                val id = when {
                                    protocol == 6 || protocol == 8 -> "7E8"
                                    "18DAF110" in ids -> "18DAF110"
                                    else -> ids.singleOrNull() ?: "18DAF110"
                                }
                                responder = id
                                verifiedRpm = decode(Pid.RPM,raw,id) ?: rpm
                            }
                        }
                        route = if (extendedPending) "P7 · Pending" else "P$protocol · "+responder.orEmpty().ifEmpty { "Auto" }
                        trace(if (extendedPending) "PENDING" else "VERIFIED","$route $description rpm=$verifiedRpm")
                        firstPage = SupportedPages.bitmap(0,initial.first)
                        ready = true
                        return verifiedRpm
                    }
                }
            } catch (_: com.aatorque.stats.obd.AdapterTimeoutException) {
                trace("SEARCH","$route timed out")
            }
            if (remaining() > 0L) pause(minOf(2000L,remaining()))
        }
        throw IOException("ECU not responding")
    }

    private fun value(pid: Pid, wait: Long = 1800L,
                      signal: UniversalPidCatalog.Signal? = null): Double? {
        val cmd = pid.command
        if (cmd in learned) {
            val quick = probe(pid,wait,responder,cmd+"1",signal).second
            if (quick != null) return quick
            disabled.add(cmd)
            learned.remove(cmd)
            trace(cmd,"Count disabled")
        }
        val start = clock()
        val reply = try { send(cmd,wait) } catch (e: com.aatorque.stats.obd.AdapterTimeoutException) {
            recordAttempt(cmd,clock()-start,null)
            throw e
        }
        val result = if (extendedPending) {
            engineReply(pid,reply,signal)?.let { (id,reading) ->
                responder = id
                extendedPending = false
                route = "P7 · $id"
                trace("VERIFIED","$route request=$cmd")
                reading
            }
        } else decode(pid,reply,responder,signal)
        if (ready && !responder.isNullOrEmpty() && result != null && pid != Pid.SPEED &&
            cmd !in disabled && reply.trim().lines().size == 1) learned.add(cmd)
        if (live && rounds <= 1 && result == null)
            rejected(pid.command,reply.take(96).replace('\r',' ').replace('\n',' '))
        recordAttempt(pid.command,clock()-start,result)
        return result
    }
    private var qualified = false
    private fun extendedReply(ids:List<Pid>,raw:String,graph:CalculationPlan):GmPacketProbe.Reply {
        val id=responder?.takeIf { it.length==8 && it.startsWith("18DAF1") }
            ?: return GmPacketProbe.Reply(null,"No engine responder")
        return CanEnvelope.decode(raw,id,1+ids.sumOf { it.bytes+1 },false,"01") { body,frames ->
            val decoded=NativePackets.decode(ids,body,graph)
            if(decoded==null) GmPacketProbe.Reply(null,"Invalid PID data")
            else GmPacketProbe.Reply(ids.map { decoded.getValue(it) },"OK",frames=frames)
        }
    }

    private fun packet(graph: CalculationPlan, ids: List<Pid>,locked:Boolean=false): Map<Pid,Double>? {
        val cmd = NativePackets.command(ids)
        if (!qualified || (!locked && cmd in failedPackets)) return null
        rates?.meter?.packet(ids)
        val size = 1 + ids.sumOf { it.bytes + 1 }
        fun request(counted: Boolean): Map<Pid,Double>? {
            val start = clock()
            val reply = try { send(if (counted) cmd+"1" else cmd,300L) }
                catch (_: com.aatorque.stats.obd.AdapterTimeoutException) { "" }
            val values = if(size>7) extendedReply(ids,reply,graph).values?.let { ids.zip(it).toMap() }
            else reply.lineSequence().mapNotNull { line ->
                payload(line,size,responder)?.let { NativePackets.decode(ids,it,graph) }
            }.distinct().toList().singleOrNull()
            recordAttempt(cmd,clock()-start,values?.values?.firstOrNull())
            if (!counted && live && drive && values != null && cmd !in disabled &&
                reply.trim().lines().size == 1) learned.add(cmd)
            return values
        }
        // Match the measured wire request. A calibrated slot gets exactly one
        // attempt, regardless of counted shortcuts, elapsed time or reply status.
        if (locked || size>7) {
            val result=request(false)
            if(!locked && result==null) failedPackets.add(cmd)
            return result
        }
        val answer = if (cmd !in learned) request(false) else request(true) ?: run {
            learned.remove(cmd)
            disabled.add(cmd)
            trace(cmd,"Counted packet rejected, retrying normal packet")
            request(false)
        }
        val separate = ids.mapNotNull { costs[it.command] }
        if (answer == null || (separate.size == ids.size && (costs[cmd] ?: 0.0)>separate.sum()*1.15)) {
            failedPackets.add(cmd)
            trace(cmd,if (answer==null) "Invalid batch; returning to individual PIDs" else "Slower batch; using individual PIDs")
        }
        return answer
    }

    private var ignitionNextAt = 0L
    private var ignitionMisses = 0
    private var ignitionSample: SourceIgnition.PowerSample? = null

    /** BCM has its own route. Read before the first frame and then on the existing schedule. */
    fun sampleIgnition(force: Boolean = false): SourceIgnition.PowerSample? {
        val now = clock()
        if (!live || !drive || !ready || !gmHeadersReady) {
            ignitionSample = null
            return null
        }
        if (!force && now < ignitionNextAt) return ignitionSample?.takeIf { it.fresh(now) }
        ignitionNextAt = now + 30000L
        val raw = try {
            com.aatorque.stats.obd.GmRoute.BODY.read(protocol,SourceIgnition.REQUEST) { cmd ->
                // Keep the diagnostic detour small. A restore failure must still cause
                // the normal connection reset; do not continue with the BCM header.
                try { send(cmd,if (cmd.startsWith("AT")) 450L else 400L) }
                catch (e: com.aatorque.stats.obd.AdapterTimeoutException) {
                    if (cmd.startsWith("AT")) throw e
                    "TIMEOUT"
                }
            }
        } catch (e: com.aatorque.stats.obd.GmRoute.RestoreException) {
            trace("IGNITION_F085","route restore failed")
            throw e
        } catch (e: IOException) {
            trace("IGNITION_F085","read unavailable: ${e.javaClass.simpleName}")
            return ignitionSample?.takeIf { it.fresh(clock()) }
        }
        val finished = clock()
        val decoded = SourceIgnition.decode(raw,finished)
        if (decoded != null) { ignitionSample = decoded; ignitionMisses = 0 }
        else ignitionMisses = (ignitionMisses+1).coerceAtMost(3)
        ignitionNextAt = finished + when (ignitionMisses) {
            0 -> 5000L
            1 -> 1000L
            2 -> 5000L
            else -> 30000L
        }
        trace("IGNITION_F085","request=22F085 bcm=142AF140 value=${decoded?.display ?: "Unavailable"} " +
            "elapsedMs=${finished-now} raw=${raw.take(192).replace('\r',' ').replace('\n',' ')}")
        return ignitionSample?.takeIf { it.fresh(finished) }
    }

    // A wake probe is independent of learned request shortcuts, diagnostics,
    // trip integration and the normal acquisition schedule.
    fun wakeRpm(): Double? {
        val reply = try { send(Pid.RPM.command,300L,traceSetup=false) }
            catch (_: com.aatorque.stats.obd.AdapterTimeoutException) { return null }
        val rpm = if (extendedPending) engineReply(Pid.RPM,reply)?.second
            else decode(Pid.RPM,reply,responder)
        return rpm?.takeIf { it in 0.0..7000.0 }
    }

    fun resumeAfterOff() {
        sessionCatalog = null
        qualified = false
        learned.clear()
        disabled.clear()
        failedPackets.clear()
        missedBundles.clear()
        rotation=null; rotationAt=0L; completedPacks=0; attemptedPacks=0; liveSupportSlots=0; liveSupportMs=0L
        previousRound = 0L
        lastPerformance = 0L
        rates?.resume(clock())
    }

    private var previousTest: PidPerformance.Run? = null
    private var testGm: GmAcquisition? = null
    private var testMoving=false
    private val testSamples=ProbeSamples()
    private var gateReads=0
    private var gateMs=0L

    private fun prepareTest(run:PidPerformance.Run) {
        if(previousTest===run) return
        previousTest=run
        testMoving=false
        testSamples.clear()
        testGm=gm?.isolatedReader()
    }

    // Test traffic uses the existing serial worker. Do not teach production packet
    // fallback, response costs or peak/trigger consumers from experimental reads.
    private fun benchmark(run: PidPerformance.Run, initial: ProbeTarget, roundStart:Long,
                          mapped: DashboardAssociations): ObdFrame {
        val graph=mapped.calculations
        prepareTest(run)
        fun exchange(cmd: String): String = try {
            link.exchange(cmd,if(cmd.startsWith("AT")) 150L else 300L)
        } catch(e: com.aatorque.stats.obd.AdapterTimeoutException) {
            if(cmd.startsWith("AT")) throw e
            "TIMEOUT"
        }
        var failure: String?=null
        var sampledAt:Long?=null
        fun readOne(target:ProbeTarget): List<Double>? {
            val ids=target.standard
            if (ids.isNotEmpty()) {
                val cmd=target.command
                val reply=exchange(if(cmd in learned) cmd+"1" else cmd)
                val text=reply.trim().uppercase()
                failure=when {
                    text in setOf("NO DATA","TIMEOUT","STOPPED","CAN ERROR","?") -> text
                    else -> payload(text,3,responder)?.takeIf { it.startsWith("7F01") }
                        ?.let { "NRC " + it.takeLast(2) } ?: "Invalid reply"
                }
                if (ids.size==1) {
                    val p=ids.first()
                    return decode(p,reply,responder,graph.signals[p])?.let { listOf(it) }
                }
                val size=1+ids.sumOf { it.bytes+1 }
                return reply.lineSequence().mapNotNull { line ->
                    payload(line,size,responder)?.let { NativePackets.decode(ids,it,graph) }
                }.distinct().toList().singleOrNull()?.let { values -> ids.map { values.getValue(it) } }
            }
            val id=target.enhanced ?: return null
            if (id=="ignition") {
                val prior=ignitionSample
                val power=try { sampleIgnition(true) }
                    catch(e: com.aatorque.stats.obd.GmRoute.RestoreException) {
                        ignitionFailed()
                        throw IOException("Test ignition route restore failed",e)
                    }
                if (power==null || power===prior) return null
                NativeFeed.ignition=power
                return listOf(power.byte.toDouble())
            }
            val reader=testGm ?: return null
            val quiet: (String,String)->Unit={ _,_-> }
            val v=when(id) {
                NativeTrip.rateId -> reader.pollFuel(clock,::exchange,quiet)?.let { sampledAt=it.at; it.litersPerHour }
                "transmission.gear" -> reader.pollGear(clock(),::exchange,quiet)
                else -> {
                    var decoded: Double?=null
                    reader.poll(setOf(id),clock(),::exchange,quiet,only=id) { _,value -> decoded=value }
                    decoded
                }
            }
            return v?.let { listOf(it) }
        }

        val singles=testTargets.filter { it.names.size==1 && it.skipped==null }.associateBy { it.command }
        val attempted=mutableSetOf<String>()
        val cycleValues=mutableMapOf<String,Double>()
        var supportReads=gateReads
        var supportMs=gateMs
        var supportOk=false
        var supportFailures=0
        var motionSupportFailed=false
        fun readTarget(target:ProbeTarget):PidPerformance.Reading {
            val before=clock()
            failure=null
            sampledAt=null
            attempted.addAll(target.coveredIds)
            val packet=if (target.standard.size>=5) {
                val raw=exchange(target.command)
                val wire=clock()-before
                extendedReply(target.standard,raw,graph).copy(wireMs=wire,
                    raw=raw.take(160).replace('\r',' ').replace('\n',' '))
            } else target.gmPacket?.let { gmPacket ->
                gmPacket.measure(clock) { cmd ->
                    exchange(cmd).also { if(cmd==gmPacket.command) sampledAt=clock() }
                }
            }
            val result=if(packet!=null) packet.values else readOne(target)
            val at=clock()
            testSamples.capture(target,result,sampledAt ?: at)
            if(result!=null) target.coveredIds.forEachIndexed { i,id -> cycleValues[id]=result[i] }
            val outcome=if(result==null && packet==null)
                GmPacketProbe.Reply(null,failure ?: "No valid reply") else packet
            return PidPerformance.Reading(at,at-before,result,outcome)
        }
        fun support(target:ProbeTarget) {
            val row=readTarget(target)
            supportReads++
            supportMs+=row.ms
            supportOk=supportOk || row.values!=null
            if(row.values==null) {
                supportFailures++
                if(target.coveredIds.any { it=="010C" || it=="010D" }) motionSupportFailed=true
            }
        }
        fun fresh(id:String,age:Long=2000L)=testSamples.sample(id,clock(),age)
        fun due(id:String,age:Long)=id !in attempted && fresh(id,age)==null
        fun supportIfDue(id:String,age:Long) {
            if(due(id,age)) singles[id]?.let(::support)
        }
        // Refresh at 500 ms, but allow the other serial motion query to
        // finish (up to 300 ms) before judging the two genuine samples.
        // Otherwise a 480 ms burst plus a 40 ms RPM reply can keep a
        // previously fresh speed from ever qualifying the burst.
        fun motion()=!motionSupportFailed && (fresh("010D",800L)?.value ?: 0.0)>0.0 &&
            (fresh("010C",800L)?.value ?: 0.0)>300.0
        val mixed=run.mixed
        val rows=mutableListOf<PidPerformance.Reading>()
        val priorMoving=testMoving || (fresh("010D",500L)?.value ?: 0.0)>0.0
        var stopped=false
        if(mixed!=null) {
            // Every mixed layout includes RPM/speed in its own core. Use
            // the scheduled replies, including the split layout's fuel/MAF.
            // Never insert a duplicate motion probe between core slots.
            repeat(mixed.core.size+1) { i ->
                if(cancelled() || PidPerformance.run!==run || stopped) return@repeat
                val t=mixed.at(i)
                rows.add(readTarget(t))
                stopped=cycleValues["010D"]?.let { it<=0.0 }==true ||
                    cycleValues["010C"]?.let { it<=300.0 }==true
            }
            testMoving=!stopped && (cycleValues["010D"] ?: 0.0)>0.0 &&
                (cycleValues["010C"] ?: 0.0)>300.0
            // A missing core reply while moving is a failure, not a pause.
            // Fully stopped or cancelled sweeps are not scored.
        } else {
            // A solo probe can supply its own RPM or speed. Other motion
            // inputs are sampled at most once per bounded burst, as needed.
            if("010C" !in initial.coveredIds) supportIfDue("010C",500L)
            // The RPM transaction may have aged the dispatcher speed.
            // Refresh it only if necessary rather than skip an entire burst.
            supportIfDue("010D",500L)
            val start=clock()
            if(!motionSupportFailed && (fresh("010D",500L)?.value ?: 0.0)>0.0 &&
                ("010C" in initial.coveredIds || (fresh("010C",800L)?.value ?: 0.0)>300.0)) {
                while(!cancelled() && PidPerformance.run===run && rows.size<32 && clock()-start<450L) {
                    val row=readTarget(initial)
                    rows.add(row)
                    stopped=cycleValues["010D"]?.let { it<=0.0 }==true ||
                        cycleValues["010C"]?.let { it<=300.0 }==true
                    if(stopped || row.values==null || initial.enhanced=="ignition") break
                }
            }
            // A long isolated transaction may outlast the motion window.
            // Refresh only the missing qualifying signal, never a fresh one.
            if(!stopped && !cancelled()) {
                if(fresh("010D",500L)==null) singles["010D"]?.let(::support)
                if(fresh("010C",500L)==null) singles["010C"]?.let(::support)
            }
            testMoving=!stopped && motion()
        }
        val fuelKey=if(protocol==7) NativeFuelRate.GM_REQUEST else "015E"
        if(!cancelled() && !stopped) {
            val deadlines=mutableListOf<String>()
            // Keep both independent fuel legs within their unchanged validity
            // window. The 1100 ms renewal margin matches live fallback.
            if(mapped.rate!=null) {
                // A rejected *experimental bundle* must not block the
                // independent fuel leg. Refresh the standalone signal only
                // at its existing renewal deadline; keep the failed probe
                // result and never reissue the rejected bundle.
                if(mixed==null && initial.coveredIds.size>1)
                    for(id in listOf("0110",fuelKey))
                        if(id in initial.coveredIds && fresh(id,1100L)==null)
                            singles[id]?.let(::support)
                if(due("0110",1100L)) deadlines.add("0110")
                if(due(fuelKey,1100L)) deadlines.add(fuelKey)
            }
            if(mixed!=null && !mixed.fourBundle) {
                // Match live fallback deadlines without stealing rotation slots.
                for((p,age) in listOf(Pid.PEDAL to 300L,Pid.TIMING to 300L,Pid.THROTTLE to 500L))
                    if(p in graph.requests && due(p.command,age)) deadlines.add(p.command)
                if(due("011F",900L)) deadlines.add("011F")
            }
            // The exact four-bundle workload has its own fuel cadence. Keep
            // its qualification honest: no rescue requests hide a failed slot.
            if(mixed?.fourBundle!=true) {
                val candidates=BundleSupport.choose(deadlines,mixed?.background.orEmpty(),
                    singles,run.isolatedProfile,attempted)
                for(t in candidates) if(!cancelled()) support(t)
            }
        }
        // An unsupported isolated PID is not a lost ECU. Prove liveness
        // with one other real motion reply only if the burst and its support
        // yielded no valid replies. Do not mask a failed mixed core.
        if(mixed==null && rows.none { it.values!=null } && !supportOk && gateReads==0 && !cancelled()) {
            listOf("010D","010C").firstOrNull { it !in attempted }?.let { singles[it]?.let(::support) }
        }
        testResponseOk=rows.any { it.values!=null } || supportOk
        val now=clock()
        val rpm=if(mixed!=null) cycleValues["010C"] else fresh("010C")?.value
        val speed=if(mixed!=null) cycleValues["010D"] else fresh("010D")?.value
        val stamps=mutableMapOf<String,Long>()
        if(rpm!=null) fresh("010C")?.let { stamps["010C"]=it.at }
        if(speed!=null) fresh("010D")?.let { stamps["010D"]=it.at }
        val maf=if(mapped.rate!=null) fresh("0110") else null
        maf?.let { stamps["0110"]=it.at }
        val direct=if(mapped.rate!=null) fresh(fuelKey)?.let {
            NativeFuelRate.direct(it.value,it.at,if(protocol==7) NativeFuelRate.Source.DIRECT_22005E
                else NativeFuelRate.Source.DIRECT_015E)
        } else null
        val estimated=if((rpm ?: 0.0)>300.0) NativeFuelRate.estimate(maf?.value,maf?.at) else null
        val flow=fuelSelector.select(direct,estimated,now)
        if(mixed==null) run.finish(rows,testMoving && !cancelled(),performanceLog)
        else {
            val moving=!stopped && !cancelled() && (testMoving ||
                (priorMoving && rows.isNotEmpty() && (rpm==null || speed==null)))
            run.finishMixed(rows,moving,roundStart,now,performanceLog,supportReads,supportMs,supportFailures)
            run.completedProfile?.let(::applyCalibration)
        }
        return ObdFrame(rpm,speed,extra=if(maf==null) emptyMap() else mapOf("0110" to maf.value),
            sampledAt=stamps,fuelRate=flow,ecuFuelRate=direct,mafFuelRate=estimated)
    }

    // Escalade live reads share the test's A/B/background sequence. Keep the
    // current frame's core separate from the timestamped background cache.
    var loadBundleProfile:(String)->String?={ null }
    var saveBundleProfile:(String,String)->Unit={ _,_ -> }
    private var profile:BundleProfile?=null
    private var profileScope:String?=null
    private fun scope()="${identity.trim()}|$protocol|$responder|$firstPage"
    private fun restoreBundles() {
        val key=scope()
        if (key==profileScope) return
        profileScope=key
        profile=BundleProfile.decode(loadBundleProfile(key))
        rotation=null
    }
    private fun applyCalibration(candidate:BundleProfile) {
        if(protocol!=7 || cancelled()) return
        val stillFailed=failedPackets.filterTo(mutableSetOf()) { candidate.samples[it]?.good!=true }
        if (candidate.choose(testTargets,targets,stillFailed)==null) {
            performanceLog("calibration retained previous plan; no complete core")
            return
        }
        profileScope=scope()
        missedBundles.clear()
        profile=candidate
        failedPackets.retainAll(stillFailed)
        rotation=null
        saveBundleProfile(scope(),candidate.encode())
        performanceLog("calibration accepted ${candidate.capacity}")
    }
    private var rotation: PidPerformance.Mixed? = null
    private var lockedRotation=false
    private val missedBundles=mutableMapOf<String,Int>()
    private var rotationMisses = -1
    private var rotationAt = 0L
    private var completedPacks = 0
    private var attemptedPacks = 0
    private var liveSupportSlots = 0
    private var liveSupportMs = 0L

    private fun fixedPlan(): PidPerformance.Mixed? {
        if (rotation==null || rotationMisses!=failedPackets.size) {
            val prior=rotation?.nextCommand
            val routeFailures=failedPackets.filterTo(mutableSetOf()) { it.startsWith("221C1B1154005E-") }
            val calibrated=profile?.let { PidPerformance.Mixed.calibrated(it,testTargets,targets,routeFailures) }
            val seedDemand=(targets+testTargets.filter { it.names.size==1 &&
                BundleProfile.baseline.samples[it.command]?.good==true }).distinctBy { it.command }
            val seed=if(calibrated==null) PidPerformance.Mixed.calibrated(BundleProfile.baseline,
                testTargets,seedDemand,failedPackets) else null
            lockedRotation=calibrated!=null
            rotation=calibrated ?: seed ?: PidPerformance.Mixed.initial(testTargets,targets,failedPackets)
            rotationMisses=failedPackets.size
            rotation?.let { next ->
                if (prior!=null) next.resumeBackground(prior)
                BundleStatus.publish(next,if(lockedRotation) profile else BundleProfile.baseline,
                    if(lockedRotation) routeFailures else failedPackets,testTargets)
                if (lockedRotation) missedBundles.forEach { (cmd,count) -> BundleStatus.missed(cmd,count) }
                trace("ROTATION","core=${next.core.map { it.command }} background=${next.background.map { it.command }}")
            }
        }
        return rotation
    }

    private fun fixedFrame(mapped:DashboardAssociations, plan:PidPerformance.Mixed,
                           raw:MutableMap<Pid,Double>, times:MutableMap<String,Long>):ObdFrame {
        val graph=mapped.calculations
        val started=clock()
        val singles=testTargets.filter { it.names.size==1 && it.skipped==null }.associateBy { it.command }
        val core=setOf(Pid.RPM,Pid.SPEED,Pid.ACTUAL,Pid.FRICTION,Pid.LOAD)
        val flow=NativeFuelRate.GM_REQUEST
        val needsFuel=graph.requests.any { it.command=="015E" }
        val gmIds=mapped.gmDemand
        val fresh=mutableSetOf<String>()
        val attemptedMembers=mutableSetOf<String>()
        fun exchange(cmd:String):String = try {
            send(cmd,if (cmd.startsWith("AT")) 150L else 300L,false)
        } catch(e:com.aatorque.stats.obd.AdapterTimeoutException) {
            if (cmd.startsWith("AT")) throw e
            "TIMEOUT"
        }
        fun save(t:ProbeTarget,v:Double?,at:Long) {
            val p=t.standard.singleOrNull()
            val id=t.enhanced ?: p?.let { graph.signals[it]?.id }
            if (p!=null && p in core) {
                if (v!=null) { raw[p]=v; times[p.command]=at }
            } else {
                val key=if (p==null && id!=null && id in gmIds) id else t.command
                schedule.record(key,v,at,0L)
                if (v!=null && id!=null) rates?.accept(listOf(id),at)
            }
            if (v!=null) fresh.add(t.command)
        }
        fun single(t:ProbeTarget) {
            attemptedMembers.add(t.command)
            val pid=t.standard.singleOrNull()
            val id=t.enhanced
            val now=clock()
            if (pid!=null) {
                if (pid !in core && !schedule.ready(t.command,now)) return
                val v=try { value(pid,300L,graph.signals[pid]) }
                    catch (_:com.aatorque.stats.obd.AdapterTimeoutException) { null }
                save(t,v,clock())
            } else if (id!=null && gm!=null) {
                val key=if(id in gmIds) id else t.command
                if (lockedRotation && t.command=="221C1B") {
                    val reading=gm.calibratedPressure(gmIds,now,::exchange,trace)
                    recordAttempt(t.command,clock()-now,reading)
                    save(t,reading,clock())
                    return
                }
                if (lockedRotation && t.command=="22199A") {
                    val reading=gm.pollGear(now,::exchange,trace)
                    recordAttempt(t.command,clock()-now,reading)
                    save(t,reading,clock())
                    return
                }
                if (!schedule.ready(key,now)) return
                val sample=when(id) {
                    NativeTrip.rateId -> gm.pollFuel(clock,::exchange,trace)?.let {
                        NativeSchedule.Sample(it.litersPerHour,it.at)
                    }
                    "transmission.gear" -> {
                        if (!gm.gearEligible(setOf(id),now)) return
                        gm.pollGear(now,::exchange,trace)?.let { NativeSchedule.Sample(it,clock()) }
                    }
                    else -> {
                        if (id !in gm.eligible(gmIds+id,now)) return
                        gm.poll(gmIds+id,now,::exchange,trace,only=id)[id]?.let { NativeSchedule.Sample(it,clock()) }
                    }
                }
                recordAttempt(t.command,clock()-now,sample?.value)
                save(t,sample?.value,sample?.at ?: clock())
            }
        }
        fun missed(t:ProbeTarget,reason:String) {
            val count=(missedBundles[t.command] ?: 0)+1
            missedBundles[t.command]=count
            BundleStatus.missed(t.command,count)
            if(count==1 || count%10==0) trace(t.command,"Missed calibrated slot count=$count reason=$reason; rotation retained")
        }
        fun request(t:ProbeTarget) {
            attemptedMembers.addAll(t.coveredIds)
            if (t.names.size==1) {
                single(t)
                if (lockedRotation && t in plan.core && t.command !in fresh) missed(t,"No qualified core reply")
                return
            }
            val before=clock()
            val gmPacket=t.gmPacket
            if (gmPacket!=null) {
                var received=before
                val response=gmPacket.measure(clock) { cmd ->
                    exchange(cmd).also { if(cmd==gmPacket.command) received=clock() }
                }
                rates?.meter?.packet(t)
                recordAttempt(t.command,clock()-before,response.values?.firstOrNull())
                if (response.values!=null) {
                    t.memberIds.forEachIndexed { i,id -> save(singles.getValue(id),response.values[i],received) }
                    return
                }
                // A newly-qualified low-overhead route is never retried blindly
                // in production. Immediately recover the known split data, then
                // exclude the route for this connection. Other locked slots keep
                // their prior missed-slot behavior.
                if (gmPacket.command=="221C1B1154005E" && gmPacket.mode!=GmPacketProbe.Route.DEDICATED) {
                    missed(t,response.reason)
                    failedPackets.add(t.command)
                    val pair=testTargets.firstOrNull { it.command=="221C1B1154" }
                    if(pair!=null) request(pair)
                    for(id in t.memberIds) if(id !in fresh) single(singles.getValue(id))
                    trace(t.command,"Low-overhead GM route rejected; restored and using split fallback for this connection")
                    return
                }
                if (lockedRotation) { missed(t,response.reason); return }
                failedPackets.add(t.command)
                trace(t.command,"Bundle rejected: ${response.reason}. Falling back for this connection.")
            } else {
                val values=packet(graph,t.standard,lockedRotation)
                if (values!=null) {
                    val at=clock()
                    for ((pid,v) in values) save(singles.getValue(pid.command),v,at)
                    batch=true
                    return
                }
                if (lockedRotation) { missed(t,"No valid response"); return }
            }
            // Never publish a partial packet. Retry complete, approved members.
            if (t.command=="01628E04" && "01628E" !in failedPackets && profile?.samples?.get("01628E")?.good!=false) {
                val pair=testTargets.firstOrNull { it.command=="01628E" }
                if (pair!=null) { request(pair); single(singles.getValue("0104")); return }
            }
            for (id in t.memberIds) single(singles.getValue(id))
        }
        batch=false
        val fastGm=plan.core.filter { it.command.startsWith("22") }
        val management=plan.core.singleOrNull { plan.fourBundle && it.command=="014911101F052F" }
        for (t in plan.core) if (t !in fastGm && t!=management) request(t)
        val end=clock()
        val calculated=graph.evaluate(raw,end-started)
        val stamp=core.mapNotNull { times[it.command] }.minOrNull() ?: started
        calculated.keys.forEach { times[it]=stamp }
        val promoted=plan.core.flatMap { it.standard }.filter { it !in core && it.command in fresh }
        for (pid in promoted) schedule.peek(pid.command,end)?.let {
            raw[pid]=it.value
            times[pid.command]=it.at
        }
        val values=calculated+(core+promoted).mapNotNull { p -> raw[p]?.let { p.command to it } }.toMap()
        rates?.accept(core.filter { it in raw }.mapNotNull { graph.signals[it]?.id },end)
        publish?.invoke(mapped,ObdFrame(raw[Pid.RPM],raw[Pid.SPEED],load=raw[Pid.LOAD],
            torque=calculated["engine.crank_torque"],hp=calculated["engine.crank_horsepower"],
            extra=values,sampledAt=times.toMap()))
        // Publish fresh management values immediately after their shared
        // response, before the slower alternating GM controller request.
        management?.let { t ->
            request(t)
            val samples=t.memberIds.filter { it in fresh }.mapNotNull { cmd ->
                schedule.peek(cmd,clock())?.let { cmd to it }
            }.toMap()
            if (samples.isNotEmpty()) publish?.invoke(mapped,ObdFrame(null,null,
                seconds=samples["011F"]?.value,extra=samples.mapValues { it.value.value },
                sampledAt=samples.mapValues { it.value.at }))
        }
        // Finish crank math and publish without waiting for the GM reply.
        for (t in fastGm) {
            request(t)
            val pressure=t.readsOilPressure
            val id=if (pressure) "engine.oil_pressure" else "transmission.gear"
            val cmd=if (pressure) "221C1B" else "22199A"
            if (cmd in fresh && id in gmIds) {
                schedule.peek(id,clock())?.let { sample ->
                    publish?.invoke(mapped,ObdFrame(null,null,
                        enhanced=mapOf(id to sample.value),sampledAt=mapOf(id to sample.at)))
                }
            }
        }
        val complete=core.all { it in raw } && (management==null || management.memberIds.all { it in fresh }) && fastGm.all {
            (if(it.readsOilPressure) "221C1B" else "22199A") in fresh
        }
        val background=plan.nextBackground()
        request(background)
        fun old(key:String,age:Long):Boolean {
            val now=clock()
            return schedule.peek(key,now)?.let { now-it.at>=age } ?: true
        }
        // Protect APL, fuel, runtime and selected-channel deadlines without
        // reissuing an already attempted slot or advancing the rotation twice.
        val due=mutableListOf<String>()
        for((p,age) in listOf(Pid.PEDAL to 300L,Pid.TIMING to 300L,Pid.THROTTLE to 500L))
            if(p in graph.requests && p.command !in attemptedMembers && old(p.command,age))
                due.add(p.command)
        if(!plan.fourBundle) {
            if(needsFuel && old("0110",1100L)) due.add("0110")
            if(needsFuel && old(flow,1100L)) due.add(flow)
            if(old("011F",900L)) due.add("011F")
        }
        val covered=(plan.core+plan.background).flatMap { it.coveredIds }.toSet()
        for(pid in graph.requests-core-graph.session) {
            if(pid.command=="015E" || pid.command in covered || pid.command in attemptedMembers) continue
            if(old(pid.command,500L)) due.add(pid.command)
        }
        val support=BundleSupport.choose(due,plan.background,singles,
            if(lockedRotation) profile else BundleProfile.baseline,attemptedMembers)
        for(t in support) {
            val before=clock()
            request(t)
            liveSupportSlots++
            liveSupportMs+=clock()-before
        }
        val now=clock()
        val extra=values.toMutableMap()
        val enhanced=mutableMapOf<String,Double>()
        fun cached(cmd:String):NativeSchedule.Sample? = schedule.sample(cmd,now)?.also { times[cmd]=it.at }
        for (pid in graph.requests + Pid.RUNTIME + Pid.MAF) {
            if (pid !in core && pid !in graph.session && pid.command!="015E")
                cached(pid.command)?.let { raw[pid]=it.value }
            raw[pid]?.let { extra[pid.command]=it }
        }
        for (id in gmIds) cached(id)?.let { enhanced[id]=it.value }
        val running=(raw[Pid.RPM] ?: 0.0) in 301.0..7000.0
        val ecu=if (needsFuel) cached(flow)?.let {
            NativeFuelRate.direct(it.value,it.at,NativeFuelRate.Source.DIRECT_22005E)
        } else null
        val maf=if (needsFuel && running) NativeFuelRate.estimate(raw[Pid.MAF],times["0110"]) else null
        val fuel=if(needsFuel) fuelSelector.select(ecu,maf,now) else null
        if (needsFuel && running) fuelPreview?.invoke(ecu,maf)
        if (rotationAt==0L) rotationAt=started
        attemptedPacks++
        if (complete) completedPacks++
        if (now-rotationAt>=30000L) {
            trace("ROTATION","live durationMs=${now-rotationAt} packs=$completedPacks/$attemptedPacks packsPerSec=${completedPacks*1000.0/(now-rotationAt)} supportSlots=$liveSupportSlots supportMs=$liveSupportMs")
            rotationAt=now; completedPacks=0; attemptedPacks=0; liveSupportSlots=0; liveSupportMs=0L
        }
        return ObdFrame(raw[Pid.RPM],raw[Pid.SPEED],raw[Pid.RUNTIME],raw[Pid.LOAD],
            calculated["engine.crank_torque"],calculated["engine.crank_horsepower"],extra,enhanced,times,sessionTimes.toMap(),
            fuelRate=fuel,ecuFuelRate=ecu,mafFuelRate=maf,
            fuelGapCause=if (running && needsFuel && fuel==null) schedule.unavailableReason(flow,now) else null)
    }

    override fun read(): ObdFrame {
        invalidReplies = 0
        missingReplies = 0
        lastReply = null
        val roundStart = clock()
        val mapped = plan()
        val graph = mapped?.calculations
        val policy = rules
        val run = PidPerformance.run
        if (mapped!=null && policy!=null && measuredPlan!==mapped) {
            targets=ProbeTarget.plan(mapped,policy,gm,protocol==7)
            rates?.meter?.configure(targets)
            testTargets=ProbeTarget.benchmarkPlan(targets,mapped.calculations,gm,protocol)
            rotation=null
            measuredPlan=mapped
        }
        if (protocol==7 && ready && !extendedPending) restoreBundles()
        val wasTesting=testing
        testing=false
        testResponseOk=false
        if (wasTesting && run==null) {
            rates?.resume(roundStart)
            rotationAt=0L; completedPacks=0; attemptedPacks=0; liveSupportSlots=0; liveSupportMs=0L
            previousTest=null
            testGm=null
            testMoving=false
            testSamples.clear()
        }
        val times = mutableMapOf<String,Long>()
        // Start with one conventional frame to qualify the responder, session
        // inputs and fuel. Other protocols retain their established poller.
        val fixed=if (run==null && drive && live && ready && protocol==7 && qualified &&
            gmHeadersReady && !extendedPending && policy!=null && mapped!=null &&
            sessionCatalog===graph?.catalog) fixedPlan() else null
        val canTest=run!=null && live && drive && ready && mapped!=null && policy!=null && !extendedPending
        if(canTest) prepareTest(requireNotNull(run))
        val mixedMotion=canTest && run?.mixed!=null && testMoving
        val cachedSpeed=if(canTest && !mixedMotion && testMoving) testSamples.sample("010D",clock(),500L)
            ?.takeIf { it.value>0.0 } else null
        gateReads=0; gateMs=0L
        val gateStart=clock()
        val speed = if (fixed!=null || mixedMotion) null else cachedSpeed?.value ?: try { value(Pid.SPEED) }
            catch (_: com.aatorque.stats.obd.AdapterTimeoutException) { null }
        if (speed != null) times[Pid.SPEED.command] = cachedSpeed?.at ?: clock()
        if(canTest && !mixedMotion && cachedSpeed==null) {
            gateReads=1; gateMs=clock()-gateStart
            if(speed==null) testSamples.forget("010D")
            else testSamples.remember("010D",speed,times.getValue("010D"))
        }
        if (run!=null && canTest && mapped!=null && policy!=null) {
            val list=if (gmHeadersReady && ignitionAllowed()) testTargets +
                ProbeTarget("22F085",listOf("Ignition"),enhanced="ignition") else testTargets
            if (protocol==7) {
                if (run.calibrationDemand==null) run.calibrationDemand=targets
                else if (run.calibrationDemand!=targets) PidPerformance.stop("PID selection changed")
            }
            val target=run.next(list,mixedMotion || (speed ?: 0.0)>0.0,clock(),performanceLog)
            if (target!=null && PidPerformance.run===run) {
                testing=true
                if (!wasTesting) rates?.resume(clock())
                return benchmark(run,target,roundStart,mapped)
            }
        }
        if (wasTesting && run!=null) rates?.resume(clock())
        rounds++
        if (graph != null && mapped != null && policy != null) {
            val ids = (graph.requests + Pid.RUNTIME + Pid.SPEED + Pid.LOAD).mapNotNull { graph.signals[it]?.id }.toSet() + mapped.gmDemand +
                if (NativeTrip.rateId in graph.requests.map { graph.signals[it]?.id }) setOf("engine.maf") else emptySet()
            rates?.configure(ids.filterTo(linkedSetOf()) {
                policy.entries[it]?.group!="Performance" || graph.group.any { p -> graph.signals[p]?.id==it }
            },clock())
        }
        if (sessionCatalog !== graph?.catalog) {
            schedule = NativeSchedule()
            sessionTimes.clear()
            sessionValues.clear()
            retryRound.clear()
            sessionCatalog = graph?.catalog
        }
        val raw = mutableMapOf<Pid,Double>()
        val attempted = mutableSetOf(Pid.SPEED)
        speed?.let { raw[Pid.SPEED] = it }
        fun collect(pid: Pid) {
            if (!attempted.add(pid)) return
            try {
                value(pid,signal=graph?.signals?.get(pid))?.let {
                    raw[pid] = it
                    times[pid.command] = clock()
                }
            } catch (e: com.aatorque.stats.obd.AdapterTimeoutException) {
                if (!drive || !ready) throw e
            }
        }
        for (pid in graph?.session.orEmpty()) {
            if (pid !in sessionValues && rounds >= (retryRound[pid] ?: 0)) {
                collect(pid)
                raw[pid]?.let {
                    sessionValues[pid] = it
                    sessionTimes[pid.command] = clock()
                }
                retryRound[pid] = rounds + 10
            }
            sessionValues[pid]?.let { raw[pid] = it }
        }
        if (fixed!=null && mapped!=null) return fixedFrame(mapped,fixed,raw,times)
        // Each performance pass has its own dependency values and source times.
        // Session inputs survive. Other groups cannot refresh this calculation.
        fun readGroup(): Map<String,Double> {
            val start = clock()
            collect(Pid.RPM)
            val group = graph?.group.orEmpty()
            batch = false
            val inputs = group.filterNot { it in attempted }.sortedBy { it.command }
            val packets = if (graph!=null && policy!=null) policy.packets(graph,inputs) else NativePackets.plan(inputs)
            for (ids in packets) {
                val values = packet(requireNotNull(graph),ids) ?: continue
                val at = clock()
                for ((id,v) in values) {
                    attempted.add(id)
                    raw[id] = v
                    times[id.command] = at
                }
                batch = true
            }
            group.forEach(::collect)
            qualified = ready && !responder.isNullOrEmpty() && group.all { it in raw } && Pid.RPM in raw
            val result = graph?.evaluate(raw,clock()-start).orEmpty()
            val end = clock()
            val stamp = (group + Pid.RPM).mapNotNull { times[it.command] }.minOrNull() ?: start
            result.keys.forEach { times[it] = stamp }
            lastPerformance = end
            // Aim for five complete sets/s. Choose the nearest request boundary.
            budget = (200L - (end-start)).coerceIn(25L,190L)
            if (result.isNotEmpty() && qualified && graph!=null && graph.group.isNotEmpty()) {
                rates?.accept((group + Pid.RPM).mapNotNull { graph.signals[it]?.id },end)
                rates?.tick(end,(raw[Pid.RPM] ?: 0.0)>300.0)
                val values = result + group.mapNotNull { id -> raw[id]?.let { id.command to it } }.toMap()
                if (mapped!=null) publish?.invoke(mapped,ObdFrame(raw[Pid.RPM],null,
                    torque=result["engine.crank_torque"],hp=result["engine.crank_horsepower"],
                    extra=values,sampledAt=times.filterKeys { it in values || it==Pid.RPM.command }))
            }
            return result
        }
        val lateGroup = drive && live && ready && graph != null && !extendedPending
        val interleave = lateGroup && publish != null && graph!=null && graph.group.isNotEmpty()
        var calculated = if (lateGroup && !interleave) emptyMap<String,Double>() else readGroup()
        fun checkpoint(anticipated: Long = 45L) {
            val elapsed = clock()-lastPerformance
            // Leave margin for the existing two-second trip/fuel validity window.
            if (!interleave || graph==null || elapsed<=0L || elapsed+anticipated/2 < budget ||
                clock()-roundStart>=900L) return
            for (p in graph.group + Pid.RPM) {
                attempted.remove(p); raw.remove(p); times.remove(p.command)
            }
            calculated.keys.forEach { times.remove(it) }
            calculated = readGroup()
        }
        fun observed(id: String, key: String, v: Double?, at: Long) {
            if (v==null || mapped==null || policy==null) return
            rates?.accept(listOf(id),at)
            publish?.invoke(mapped,ObdFrame(if(key==Pid.RPM.command) v else null,
                if(key==Pid.SPEED.command) v else null, if(key==Pid.RUNTIME.command) v else null,
                if(key==Pid.LOAD.command) v else null, extra=mapOf(key to v),
                enhanced=if(key==id) mapOf(id to v) else emptyMap(), sampledAt=mapOf(key to at)))
        }
        if (speed!=null) observed("vehicle.speed",Pid.SPEED.command,speed,times.getValue(Pid.SPEED.command))
        val extra = mutableMapOf<String,Double>()
        val enhanced = mutableMapOf<String,Double>()
        val directFuel = graph?.requests?.firstOrNull { it.command == "015E" }
        var fuelRate: NativeFuelRate.Sample? = null
        var fuelGapCause: String? = null
        var ecuFuelRate: NativeFuelRate.Sample? = null
        var mafFuelRate: NativeFuelRate.Sample? = null
        if (drive && live && graph != null) {
            if (!lateGroup) collect(Pid.LOAD)
            // Keep the existing standard binding/consumer ID, but do not poll 015E
            // on the Escalade protocol. GM acquisition has its own schedule key.
            val gmFuel = directFuel != null && ready && protocol == 7
            val fuelMethods = listOfNotNull(directFuel?.takeUnless { gmFuel },
                Pid.MAF.takeIf { directFuel != null && it in graph.signals }).toSet()
            val visible = demand().mapNotNull { mapped?.bindings?.get(it)?.signal?.id }.toSet()
            val promoted = visible - previousVisible
            previousVisible = visible
            val demandGm = if (gm != null && ready && gmHeadersReady) requireNotNull(mapped).gmDemand else emptySet()
            val eligible = gm?.eligible(demandGm,clock()).orEmpty() +
                if (gm?.gearEligible(demandGm,clock()) == true) listOf("transmission.gear") else emptyList()
            val optional = (graph.remaining + fuelMethods)
                .filter { it !in attempted && it != Pid.RUNTIME && it != Pid.RPM && it != Pid.LOAD &&
                    !(gmFuel && it == directFuel) }
            val runtime = Pid.RUNTIME.command
            val fuelKey = NativeFuelRate.GM_REQUEST
            schedule.retain(optional.map { it.command }.toSet() + demandGm + runtime +
                if (gmFuel) setOf(fuelKey) else emptySet())

            fun scheduled(pid: Pid, period: Long) {
                if (!schedule.ready(pid.command,clock())) return
                checkpoint(costs[pid.command]?.toLong() ?: 45L)
                val sample = try { value(pid,300L,graph.signals[pid]) }
                    catch (_: com.aatorque.stats.obd.AdapterTimeoutException) { null }
                val at = clock()
                schedule.record(pid.command,sample,at,if(period==1000L && rates?.pressure==true) 1250L else period)
                graph.signals[pid]?.let { observed(it.id,pid.command,sample,at) }
            }
            fun ecmExchange(cmd: String): String = try {
                send(cmd,if (cmd.startsWith("AT")) 150L else 400L,traceSetup=false)
            } catch (e: com.aatorque.stats.obd.AdapterTimeoutException) {
                if (cmd.startsWith("AT")) throw e
                "TIMEOUT"
            }
            // Both methods bypass the optional slow queue. Successful methods run
            // every round on Auto; dedicated GM routing is bounded to one read
            // per 750 ms. Read MAF first, then the direct ECU method.
            listOfNotNull(Pid.MAF.takeIf { it in fuelMethods },directFuel?.takeUnless { gmFuel }).forEach { pid ->
                if (pid in optional) scheduled(pid,0L)
            }
            if (gmFuel && gm != null && schedule.ready(fuelKey,clock())) {
                checkpoint(costs[fuelKey]?.toLong() ?: 65L)
                val began = clock()
                val sample = gm.pollFuel(clock,::ecmExchange,trace)
                recordAttempt(fuelKey,clock()-began,sample?.litersPerHour)
                if (sample!=null) rates?.accept(listOf(NativeTrip.rateId),sample.at)
                schedule.record(fuelKey,sample?.litersPerHour,sample?.at ?: clock(),gm.fuelPeriodMs)
            }
            // Let diagnostics see fresh inputs without synthesizing a trip frame.
            if (directFuel != null && (raw[Pid.RPM] ?: 0.0) in 301.0..7000.0) {
                fuelPreview?.let { preview ->
                    val at = clock()
                    val ecu = schedule.peek(if (gmFuel) fuelKey else directFuel.command,at)?.let {
                        NativeFuelRate.direct(it.value,it.at,if (gmFuel) NativeFuelRate.Source.DIRECT_22005E
                            else NativeFuelRate.Source.DIRECT_015E)
                    }
                    val maf = schedule.peek(Pid.MAF.command,at)?.let { NativeFuelRate.estimate(it.value,it.at) }
                    preview(ecu,maf)
                }
            }
            val packed = mutableSetOf<Pid>()
            if (lateGroup && policy!=null && qualified) {
                val fastInputs = optional.filter { it !in fuelMethods && graph.signals[it]?.priority == UniversalPidCatalog.Priority.FAST && schedule.ready(it.command,clock()) } + Pid.LOAD
                for (ids in policy.packets(graph,fastInputs)) {
                    checkpoint(costs[NativePackets.command(ids)]?.toLong() ?: 60L)
                    val reply = packet(graph,ids) ?: continue
                    val at = clock()
                    for ((p,v) in reply) {
                        packed.add(p)
                        if (p==Pid.LOAD) { raw[p]=v; times[p.command]=at; attempted.add(p) }
                        else schedule.record(p.command,v,at,0L)
                        observed(graph.signals.getValue(p).id,p.command,v,at)
                    }
                }
            }
            val slower = mutableMapOf<String,Pid>()
            for (pid in optional) {
                if (pid in packed || pid in fuelMethods || (lateGroup && pid == Pid.PEDAL)) continue
                if (graph.signals[pid]?.priority == UniversalPidCatalog.Priority.FAST)
                    scheduled(pid,0L)
                else slower[pid.command] = pid
            }
            if (Pid.RUNTIME !in attempted) scheduled(Pid.RUNTIME,500L)
            val pressure = "engine.oil_pressure"
            val fast = pressure.takeIf { it in eligible && schedule.ready(it,clock()) }
            val candidates = eligible.filterNot { it == pressure } + slower.keys
            fun signalFor(key: String) = slower[key]?.let { graph.signals[it]?.id } ?: key
            val foreground = candidates.filterTo(mutableSetOf()) { signalFor(it) in visible }
            schedule.promote(foreground.filterTo(mutableSetOf()) { signalFor(it) in promoted },clock())
            // Include the next round's queue and route latency in the expiry guard.
            val slowKeys = if (interleave) schedule.protect(candidates,clock(),previousRound+250L,foreground)
                else schedule.slowReads(candidates,clock())
            // Combine only selected due standard reads. Enhanced routes remain isolated.
            if (policy!=null && qualified) {
                val due = slowKeys.mapNotNull { slower[it] }
                for (ids in policy.packets(graph,due)) {
                    checkpoint(65L)
                    val values = packet(graph,ids) ?: continue
                    val at = clock()
                    for ((id,v) in values) {
                        packed.add(id)
                        val entry = graph.signals.getValue(id)
                        val period = if (entry.id in visible) 300L else policy.entries.getValue(entry.id).period
                        schedule.record(id.command,v,at,if(period>=1000L && rates?.pressure==true) 1250L else period)
                        observed(entry.id,id.command,v,at)
                    }
                }
            }
            for (next in listOfNotNull(fast) + slowKeys) {
                if (slower[next]?.let { it in packed } == true) continue
                checkpoint(60L)
                val pid = slower[next]
                if (pid != null) {
                    val slow = graph.signals[pid]?.priority == UniversalPidCatalog.Priority.SLOW
                    scheduled(pid,if (slow && next !in foreground) 1000L else 300L)
                } else if (gm != null && next == "transmission.gear") {
                    val began = clock()
                    val result = gm.pollGear(began,{ cmd ->
                        try { send(cmd,300L) }
                        catch (_: com.aatorque.stats.obd.AdapterTimeoutException) { "TIMEOUT" }
                    },trace)
                    recordAttempt("22199A",clock()-began,result)
                    observed(next,next,result,clock())
                    schedule.record(next,result,clock(),if (result == null) 0L else 300L)
                } else if (gm != null) {
                    var began = clock()
                    val result = gm.poll(demandGm,clock(),{ cmd ->
                        began = clock()
                        try { send(cmd,300L) }
                        catch (e: com.aatorque.stats.obd.AdapterTimeoutException) {
                            if (cmd.startsWith("AT")) throw e
                            "TIMEOUT"
                        }
                    },trace,only=next) { cmd,v -> recordAttempt(cmd,clock()-began,v) }
                    val period = when {
                        result[next] == null -> 0L
                        next == "engine.oil_pressure" -> 0L
                        next in foreground -> 300L
                        else -> 1000L
                    }
                    observed(next,next,result[next],clock())
                    schedule.record(next,result[next],clock(),if(period==1000L && rates?.pressure==true) 1250L else period)
                }
            }
            if (lateGroup) {
                if (!interleave) calculated = readGroup()
                if (Pid.LOAD !in packed) {
                    checkpoint()
                    collect(Pid.LOAD)
                    observed("engine.load",Pid.LOAD.command,raw[Pid.LOAD],clock())
                }
                if (Pid.PEDAL in optional && Pid.PEDAL !in packed) scheduled(Pid.PEDAL,0L)
            }
            checkpoint(55L)
            if (interleave && clock()-lastPerformance > 500L) {
                for (p in graph.group + Pid.RPM) {
                    attempted.remove(p); raw.remove(p); times.remove(p.command)
                }
                calculated.keys.forEach { times.remove(it) }
                calculated = readGroup()
            }
            val running = (raw[Pid.RPM] ?: 0.0) in 301.0..7000.0
            val now = clock()
            for (pid in optional + Pid.RUNTIME) {
                if (pid in attempted) continue
                schedule.sample(pid.command,now)?.let {
                    raw[pid] = it.value
                    times[pid.command] = it.at
                }
            }
            if (directFuel != null) {
                ecuFuelRate = if (gmFuel) {
                    schedule.sample(fuelKey,now)?.let {
                        NativeFuelRate.direct(it.value,it.at,NativeFuelRate.Source.DIRECT_22005E)
                    }
                } else NativeFuelRate.direct(raw[directFuel],times[directFuel.command])?.takeIf { it.fresh(now) }
                mafFuelRate = if (running) NativeFuelRate.estimate(raw[Pid.MAF],times[Pid.MAF.command])?.takeIf { it.fresh(now) } else null
                fuelRate = fuelSelector.select(ecuFuelRate,mafFuelRate,now)
                if (fuelRate == null && running)
                    fuelGapCause = (fuelMethods.map { it.command } + if (gmFuel) listOf(fuelKey) else emptyList())
                        .joinToString(";") { it + ":" + schedule.unavailableReason(it,now) }
                // Preserve independent physical readings (never replace raw MAF).
                raw[Pid.MAF]?.let { extra[Pid.MAF.command] = it }
            }
            for (id in demandGm) schedule.sample(id,now)?.let {
                enhanced[id] = it.value
                times[id] = it.at
            }
        } else {
            collect(Pid.RUNTIME)
            collect(Pid.LOAD)
            graph?.remaining?.forEach(::collect)
        }
        extra.putAll(calculated)
        if (graph != null) {
            for (pid in graph.requests) raw[pid]?.let { extra[pid.command] = it }
        } else if (drive) {
            for (key in demand().map(NativeFeed::key).distinct()) {
                val request = NativeFeed.additional[key] ?: continue
                collect(request)
                raw[request]?.let { extra[key] = it }
            }
        }
        previousRound=clock()-roundStart
        return ObdFrame(raw[Pid.RPM],speed,raw[Pid.RUNTIME],raw[Pid.LOAD],
            calculated["engine.crank_torque"],calculated["engine.crank_horsepower"],extra,enhanced,times,sessionTimes.toMap(),
            trip=emptyMap(),fuelRate=fuelRate,fuelGapCause=fuelGapCause,ecuFuelRate=ecuFuelRate,mafFuelRate=mafFuelRate)
    }
}
