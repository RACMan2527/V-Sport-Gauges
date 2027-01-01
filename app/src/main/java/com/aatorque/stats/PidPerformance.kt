package com.aatorque.stats

import com.aatorque.stats.NativeObd.Pid

/** Live targets and test-only probes share a reading format, not a demand list. */
internal data class ProbeTarget(val command: String, val names: List<String>, val standard: List<Pid> = emptyList(),
                               val enhanced: String? = null, val targetMs: Long = 1000L,
                               val gmPacket: GmPacketProbe? = null, val skipped: String? = null) {
    val memberIds get() = gmPacket?.fields?.map { it.request } ?: standard.map { it.command }
    val coveredIds get() = memberIds.ifEmpty { listOf(command) }
    val readsOilPressure get() = command=="221C1B" || "221C1B" in memberIds
    val label get() = gmPacket?.title ?: if (names.size == 1) names.first() else "Batch " + command
    companion object {
        private val groups = listOf(
            listOf(Pid.RPM,Pid.SPEED), listOf(Pid.ACTUAL,Pid.FRICTION,Pid.LOAD), listOf(Pid.ACTUAL,Pid.FRICTION),
            listOf(Pid.PEDAL,Pid.THROTTLE,Pid.TIMING), listOf(Pid.PEDAL,Pid.THROTTLE,Pid.LOAD), listOf(Pid.MAF,Pid.RUNTIME),
            listOf(Pid.COOLANT,Pid.FUEL)
        )
        private val ab=listOf(Pid.RPM,Pid.SPEED,Pid.ACTUAL,Pid.FRICTION,Pid.LOAD)
        private val c=listOf(Pid.PEDAL,Pid.THROTTLE,Pid.TIMING)
        private val d=listOf(Pid.MAF,Pid.RUNTIME)
        private val e=listOf(Pid.COOLANT,Pid.FUEL)
        private val extended=listOf(ab,ab+Pid.PEDAL,ab+Pid.MAF,ab+Pid.THROTTLE,ab+Pid.TIMING,
            c+d,c+d+Pid.COOLANT,c+e,listOf(Pid.PEDAL,Pid.THROTTLE)+d+e,
            listOf(Pid.THROTTLE,Pid.TIMING)+d+e)
        private val gmSignals = mapOf(
            "221C1B" to "engine.oil_pressure", "221154" to "engine.oil_temp",
            "22199A" to "transmission.gear", "221940" to "transmission.temperature",
            "22005E" to NativeTrip.rateId
        )

        // Shared candidate inventory. Diagnostics also exercises each baseline independently.
        fun benchmarkPlan(active: List<ProbeTarget>, graph: CalculationPlan, gm: GmAcquisition?,
                          protocol: Int): List<ProbeTarget> {
            val (individual,existing)=active.partition { it.names.size==1 }
            val singles=individual.associateBy { it.command }.toMutableMap()
            val batches=mutableListOf<ProbeTarget>()
            for (group in (if(protocol==7) groups+extended else groups).filter { g -> g.all { it in graph.signals } }) {
                val cmd=NativePackets.command(group)
                if (protocol !in 6..9) {
                    batches.add(ProbeTarget(cmd,listOf("Standard batch"),skipped="Needs CAN"))
                    continue
                }
                val names=group.map { pid ->
                    singles.getOrPut(pid.command) {
                        ProbeTarget(pid.command,listOf(graph.signals[pid]?.label ?: pid.command),listOf(pid))
                    }.label
                }
                batches.add(ProbeTarget(cmd,names,group))
            }
            val reader=gm?.takeIf { protocol==7 }
            val packets=reader?.benchmarkPackets().orEmpty().associateBy { it.command }
            for (group in GmPacketProbe.groups) {
                val packet=packets[group.command]
                val names=group.ids.mapNotNull { cmd ->
                    val id=gmSignals.getValue(cmd)
                    if (reader?.commandFor(id)!=cmd) return@mapNotNull null
                    singles.getOrPut(cmd) {
                        ProbeTarget(cmd,listOf(graph.catalog.resolve(id)?.label ?: id),enhanced=id)
                    }.label
                }
                val reason=when {
                    protocol!=7 -> "Needs P7"
                    reader==null -> "No GM reader"
                    names.size!=group.ids.size -> "Missing PID"
                    packet==null -> "Route off"
                    else -> null
                }
                batches.add(if (reason==null) ProbeTarget(group.command,names,gmPacket=packet)
                    else ProbeTarget(group.command,listOf(group.title),skipped=reason))
            }
            // Same read-only command, independently qualified routes. Only the
            // packet's actual command reaches the transport; the key labels its result.
            val triple=batches.firstOrNull { it.command=="221C1B1154005E" && it.skipped==null }
            triple?.gmPacket?.let { p ->
                val idx=batches.indexOf(triple)
                val auto=p.copy(title="GM oil + flow (Auto)",mode=GmPacketProbe.Route.AUTO)
                val physical=p.copy(title="GM oil + flow (Physical)",mode=GmPacketProbe.Route.PHYSICAL)
                batches.add(idx,triple.copy(command=auto.key,gmPacket=auto))
                batches.add(idx+1,triple.copy(command=physical.key,gmPacket=physical))
            }
            return singles.values.toList() + (batches+existing).distinctBy { it.command }
        }

        fun plan(plan: DashboardAssociations, rules: AcquisitionRules, gm: GmAcquisition?, p7: Boolean): List<ProbeTarget> {
            val graph = plan.calculations
            val active = (graph.requests + listOf(Pid.RPM,Pid.SPEED,Pid.RUNTIME,Pid.LOAD)).toMutableSet()
            val fuel = active.firstOrNull { it.command == "015E" }
            if (fuel != null) active.add(Pid.MAF)
            if (p7 && fuel != null) active.remove(fuel)
            fun name(p: Pid) = graph.signals[p]?.label ?: p.command
            val singles = active.map { ProbeTarget(it.command,listOf(name(it)),listOf(it)) }.toMutableList()
            if (p7 && gm != null) {
                val ids = plan.gmDemand + listOfNotNull(NativeTrip.rateId.takeIf { fuel != null })
                for (id in ids) {
                    val cmd = gm.commandFor(id) ?: continue
                    val label = when(id) {
                        NativeTrip.rateId -> "ECU fuel rate"
                        else -> graph.catalog.resolve(id)?.label ?: id
                    }
                    singles.add(ProbeTarget(cmd,listOf(label),enhanced=id))
                }
            }
            // Match the production packet planner, including separation of fast and slow inputs.
            val fast = active.filter { it !in graph.group && it !in graph.session &&
                graph.signals[it]?.priority == UniversalPidCatalog.Priority.FAST && it != Pid.LOAD } + Pid.LOAD
            val rest = active - graph.group - graph.session - fast.toSet()
            val batches = listOf(graph.group.filterNot { it == Pid.RPM }.sortedBy { it.command },fast,rest.toList())
                .flatMap { rules.packets(graph,it) }.map { ProbeTarget(NativePackets.command(it),it.map(::name),it) }
            return singles.map { target ->
                val id = target.enhanced ?: target.standard.singleOrNull()?.let { graph.signals[it]?.id }
                val rule = id?.let { rules.entries[it] }
                target.copy(targetMs = if (rule?.group == "Performance") 200L else rule?.period ?: 1000L)
            } + batches
        }
    }
}

/** A test-local cache only. Keep physical timestamps, never substitute cached
 * values into a measured packet, and never extend the fuel validity window. */
internal class ProbeSamples {
    private val values=mutableMapOf<String,NativeSchedule.Sample>()
    fun clear()=values.clear()
    fun remember(id:String,value:Double?,at:Long) {
        if (value!=null) values[id]=NativeSchedule.Sample(value,at)
    }
    fun forget(id:String) { values.remove(id) }
    fun sample(id:String,now:Long,maxAge:Long=2000L)=
        values[id]?.takeIf { now-it.at in 0L..maxAge }
    fun capture(target:ProbeTarget,read:List<Double>?,at:Long) {
        if (read!=null && read.size==target.coveredIds.size)
            target.coveredIds.forEachIndexed { i,id -> remember(id,read[i],at) }
    }
}

/** Rolling physical reply times. Never infer sensor changes from receipt timestamps. */
internal class ReplyMeter {
    data class Row(val command: String, val name: String, val interval: Double?, val response: Long?,
                   val age: Long?, val status: String, val replies: Int, val failures: Int, val targetHz:Double?=null) {
        val hz get() = interval?.takeIf { it > 0 }?.let { 1000.0/it }
    }
    private data class Attempt(val at: Long,val cost: Long,val error: String?)
    private val history = linkedMapOf<String,java.util.ArrayDeque<Attempt>>()
    private var targets = emptyList<ProbeTarget>()
    private val requests = mutableMapOf<String,List<String>>()
    private var expectedPeriods:Map<String,Double> = emptyMap()
    fun setPeriods(periods:Map<String,Double>) { expectedPeriods=periods }
    fun configure(plan: List<ProbeTarget>) {
        targets=plan.filter { it.names.size==1 }
        val keys=targets.map { it.command }.toSet()
        history.keys.retainAll(keys)
        requests.clear()
        targets.forEach { requests[it.command]=listOf(it.command) }
        plan.filter { it.names.size>1 }.forEach { t -> requests[t.command]=t.standard.map { it.command } }
    }
    fun packet(target: ProbeTarget) { requests[target.command]=target.memberIds }
    fun packet(ids: List<Pid>) { requests[NativePackets.command(ids)]=ids.map { it.command } }
    fun clear() = history.clear()
    fun attempt(command: String, at: Long, cost: Long, error: String?) {
        val key=if(command.startsWith("01") && command.length%2==1 && command.endsWith("1")) command.dropLast(1) else command
        for (id in requests[key] ?: return) {
            val q=history.getOrPut(id) { java.util.ArrayDeque() }
            q.addLast(Attempt(at,cost,error))
            while(q.size>1 && q.peekFirst().at<at-10000L) q.removeFirst()
        }
    }
    fun rows(now: Long)=targets.map { target ->
        val q=history[target.command]
        val window=q?.filter { it.at>now-10000L && it.at<=now }.orEmpty()
        val good=window.filter { it.error==null }
        // Do not treat a transport interruption as a successful polling interval.
        // Start a new cadence measurement after recovery, but keep the attempt counts.
        val cadence=window.takeLastWhile { it.error==null }
        val interval=if(cadence.size<2) null else (cadence.last().at-cadence.first().at).toDouble()/(cadence.size-1)
        val age=q?.lastOrNull { it.error==null && it.at<=now }?.let { now-it.at }
        // Target cadence and a missing expected update are different conditions.
        // Preserve the two-second validity limit and explicit failures. A healthy
        // slower rotation is below target, not intermittently overdue each cycle.
        val calibrated=expectedPeriods[target.command]
        val targetPeriod=calibrated ?: target.targetMs.toDouble()
        // A fixed measured cadence is the reference, not an aspirational PID policy.
        // Keep late-reply and 2-second expiry reporting independent of target attainment.
        val expected=if(calibrated!=null) calibrated*1.5 else maxOf(targetPeriod,(interval ?: 0.0)*1.5)
        val acceptable=targetPeriod*(if(calibrated!=null) 1.15 else 1.0)
        val lastAttempt=q?.lastOrNull { it.at<=now }
        val status=when {
            lastAttempt?.error != null -> lastAttempt.error
            target.targetMs == 0L -> "Session"
            lastAttempt==null -> "Awaiting"
            age != null && age > 2000L -> "Expired"
            window.isEmpty() -> "No requests"
            age != null && age > expected -> "Overdue"
            interval != null && interval > acceptable -> "Below target"
            else -> "Responding"
        }
        Row(target.command,target.label,interval,good.map { it.cost }.sorted().let { if(it.isEmpty()) null else
            (it[(it.size-1)/2]+it[it.size/2])/2 },age,status,good.size,window.size-good.size, targetPeriod.takeIf { it>0 }?.let { 1000.0/it })
    }
}

/** One worker owns accumulation. UI reads immutable snapshots and can revoke a run. */
internal object PidPerformance {
    data class Result(val command: String,val name: String,val ok: Int,val attempts: Int,
                      val median: Long?,val p95: Long?,val interval: Long?,val changes: Int,
                      val changeInterval: Long?,val normal: Long?,val comparison: String? = null)
    data class Screen(val active: Boolean=false,val message: String="Ready",val index: Int=0,
                      val count: Int=0,val results: List<Result> = emptyList(),val capacity:String?=null,
                      val schedule:List<ScheduleRow> = emptyList())
    data class ScheduleRow(val command:String,val members:String,val slot:String,val hz:Double,
                           val averageMs:Long?,val median:Long?,val p95:Long?)
    data class Reading(val at: Long, val ms: Long, val values: List<Double>?, val packet: GmPacketProbe.Reply? = null)
    @Volatile var screen=Screen()
        private set
    @Volatile var run: Run?=null
        private set
    @Synchronized fun start() {
        if (run!=null) return
        screen=Screen(true,"Waiting for motion")
        run=Run(NativeRates.latest.physical.associate { it.command to it.interval?.toLong() })
    }
    @Synchronized fun stop(reason: String) {
        if (run==null) return
        run=null
        screen=screen.copy(active=false,message=reason)
    }
    @Synchronized fun calibrationOutcome(accepted:Boolean) {
        if(!screen.active && screen.schedule.isNotEmpty())
            screen=screen.copy(message=if(accepted) "Complete · Schedule saved" else "Complete · Previous schedule retained")
    }
    @Synchronized private fun show(owner: Run, next: Screen) {
        if (run!==owner) return
        screen=next
        if (!next.active) run=null
    }
    /** One core set and one rotating background read per cycle. Only validated
     * requests enter the rotation. The clock includes support and worker gaps. */
    class Mixed private constructor(val core: List<ProbeTarget>,val background: List<ProbeTarget>) {
        companion object {
            const val DURATION=30000L
            fun qualified(targets: List<ProbeTarget>,results: List<Result>): Mixed? {
                val passed=results.filter { it.attempts>0 && it.ok==it.attempts }.map { it.command }.toSet()
                return select(targets.filter { it.command in passed })
            }
            // Keep multi-frame Mode 01 and cross-controller experiments out of the initial rotation.
            // Missing catalog entries or disabled routes must never be bypassed.
            fun initial(all:List<ProbeTarget>,active:List<ProbeTarget>,failed:Set<String>):Mixed? {
                val initial=select(all.filter { it.skipped==null && it.command !in failed }) ?: return null
                val covered=(initial.core+initial.background).flatMap { it.memberIds.ifEmpty { listOf(it.command) } }.toSet()
                val extra=active.filter { it.enhanced!=null && it.command !in covered }
                return if(extra.isEmpty()) initial else Mixed(initial.core,initial.background+extra)
            }

            fun calibrated(profile:BundleProfile,all:List<ProbeTarget>,active:List<ProbeTarget>,
                           failed:Set<String>):Mixed? =
                profile.choose(all,active,failed)?.let { Mixed(it.first,it.second) }

            private fun select(targets:List<ProbeTarget>): Mixed? {
                val available=targets.associateBy { it.command }
                fun choose(vararg options:String): List<ProbeTarget> {
                    for (option in options) {
                        val ids=option.split(" ")
                        if (ids.all { it in available }) return ids.map { available.getValue(it) }
                    }
                    return emptyList()
                }
                val speed=choose("010C0D","010C 010D")
                val torque=choose("01628E04","01628E 0104","0162 018E 0104")
                val oil=choose("221C1B1154","221C1B")
                val gear=choose("22199A1940","22199A")
                val temp=if(oil.singleOrNull()?.command=="221C1B1154") emptyList() else choose("221154")
                val other=choose("0149110E","0149 0111 010E","0149","0111","010E")+
                    choose("01101F","0110 011F","0110","011F")+
                    choose("01052F","0105 012F","0105","012F")+
                    temp+
                    (if (gear.singleOrNull()?.command=="22199A1940") emptyList() else choose("221940"))+
                    choose("22005E")
                if (speed.isEmpty() || torque.isEmpty() || other.isEmpty()) return null
                return Mixed(speed+torque+oil+gear,other)
            }
        }
        val fourBundle get()=(core+background).map { it.gmPacket?.command ?: it.command }.toSet()==setOf(
            "010C0D628E040E","221C1B1154005E","22199A1940","014911101F052F")
        var elapsed=0L
            private set
        private var lastEnd: Long?=null
        private var position=0
        private var rotation=0
        private var valid=true
        private var packs=0
        private var cycles=0
        private var values=0
        private var work=0L
        private var supportReads=0
        private var supportMs=0L
        private var supportFailures=0
        private val latency=mutableListOf<Long>()
        private val latencySum=mutableMapOf<String,Long>()
        private val slotLatency=mutableMapOf<String,MutableList<Long>>()
        private val lastSignalAt=mutableMapOf<String,Long>()
        private val maxSignalGap=mutableMapOf<String,Long>()
        private val attempts=linkedMapOf<String,Int>()
        private val failures=linkedMapOf<String,Int>()
        private var lastManagementAt:Long?=null
        private var maxManagementGap=0L
        private fun rate(count:Int)=String.format(java.util.Locale.US,"%.2f",1000.0*count/elapsed.coerceAtLeast(1))
        val summary get()="${rate(packs)} packs/s · ${rate(latency.size)} reads/s · ${rate(values)} values/s · ${failures.values.sum()+supportFailures} failed"
        val nextCommand get()=background[rotation].command
        fun resumeBackground(command:String) {
            rotation=background.indexOfFirst { it.command==command }.coerceAtLeast(0)
        }
        fun nextBackground(): ProbeTarget {
            val target=background[rotation]
            rotation=(rotation+1)%background.size
            return target
        }
        val current get()=core.getOrNull(position) ?: background[rotation]
        fun pause() {
            lastEnd=null
            lastManagementAt=null
            lastSignalAt.clear()
            position=0
            valid=true
        }
        // Preview the sequence without committing reads until motion is verified.
        fun at(offset:Int): ProbeTarget {
            val index=position+offset
            val width=core.size+1
            return core.getOrNull(index%width) ?: background[(rotation+index/width)%background.size]
        }
        fun record(start:Long,end:Long,rows:List<Reading>,extraReads:Int=0,extraMs:Long=0L,extraFailures:Int=0) {
            supportReads+=extraReads
            supportMs+=extraMs
            supportFailures+=extraFailures
            elapsed+=(end-(lastEnd ?: start)).coerceAtLeast(0L)
            lastEnd=end
            for (row in rows) {
                val cmd=current.command
                work+=row.ms
                attempts[cmd]=(attempts[cmd] ?: 0)+1
                if (row.values==null) failures[cmd]=(failures[cmd] ?: 0)+1
                else {
                    if (cmd=="014911101F052F") {
                        lastManagementAt?.let { maxManagementGap=maxOf(maxManagementGap,row.at-it) }
                        lastManagementAt=row.at
                    }
                    latency.add(row.ms)
                    latencySum[cmd]=(latencySum[cmd] ?: 0L)+row.ms
                    slotLatency.getOrPut(cmd) { mutableListOf() }.add(row.ms)
                    for(id in current.coveredIds) {
                        lastSignalAt.put(id,row.at)?.let { prior ->
                            maxSignalGap[id]=maxOf(maxSignalGap[id] ?: 0L,row.at-prior)
                        }
                    }
                    values+=row.values.size
                }
                if (position<core.size) {
                    valid=valid && row.values!=null
                    if (++position==core.size) {
                        cycles++
                        if (valid) packs++
                    }
                } else {
                    nextBackground()
                    position=0
                    valid=true
                }
            }
        }
        private fun completeWithoutFailures()=elapsed>=DURATION && packs>=3 && packs==cycles &&
            failures.isEmpty() && supportFailures==0 && (core+background).all { (attempts[it.command] ?: 0)>0 }

        // Only a clean but slow weighted run may automatically retry the split.
        // Actual request failures retain the existing fail-closed policy.
        fun shouldTestSplit()=fourBundle && elapsed>=DURATION &&
            ((completeWithoutFailures() && ((attempts["014911101F052F"] ?: 0)*100000L < elapsed*327L || maxManagementGap>400L)) ||
                background.any { it.gmPacket?.command=="221C1B1154005E" && (failures[it.command] ?: 0)>0 })
        private fun measuredRate(count:Int)=1000.0*count/elapsed.coerceAtLeast(1)
        fun scheduleRows():List<ScheduleRow> =
            (core+background).map { t ->
                val sorted=slotLatency[t.command].orEmpty().sorted()
                fun percentile(p:Int)=if(sorted.isEmpty()) null else sorted[(sorted.size*p-1)/100]
                val n=sorted.size
                val shortNames=mapOf("010C" to "RPM","010D" to "Speed","0162" to "Torque",
                    "018E" to "Friction","0104" to "Load","0149" to "Pedal","0111" to "Throttle",
                    "010E" to "Timing","0110" to "MAF","011F" to "Runtime","0105" to "Coolant",
                    "012F" to "Fuel level","221C1B" to "Oil pressure","221154" to "Oil temp",
                    "22199A" to "Gear","221940" to "Trans temp","22005E" to "Fuel rate")
                ScheduleRow(t.command,t.coveredIds.mapIndexed { i,id -> shortNames[id] ?: t.names.getOrElse(i) { id } }.joinToString(" + "),
                    if(t in core) "Every cycle" else "Rotate "+(background.indexOf(t)+1),
                    measuredRate(n),latencySum[t.command]?.let { if(n>0) it/n else null },percentile(50),percentile(95))
            }
        fun calibration(results:List<Result>):BundleProfile? {
            if (!completeWithoutFailures()) return null
            val exact=fourBundle
            // Protect the observed 3.27 Hz performance baseline and the
            // 400 ms APL input window. B and C alternate at half the
            // A/D cadence; the mixed test measures real route overhead.
            if (shouldTestSplit()) return null
            // Fixed schedules must qualify without routine deadline rescue reads.
            // Preserve the established fuel validity and APL trigger age.
            if(listOf("010C","0104","0149").any { (maxSignalGap[it] ?: 0L)>400L } ||
                listOf("0110","011F","22005E").any { (maxSignalGap[it] ?: 0L)>2000L }) return null
            val result=BundleProfile.from(results,failures,summary + if (exact) " · weighted four-bundle qualified route=" +
                background.first { it.gmPacket?.command=="221C1B1154005E" || it.command=="221C1B1154005E" }.command else "")
            val frozen=BundleProfile.Frozen(core.map { it.command },background.map { it.command },
                measuredRate(packs),measuredRate(values),scheduleRows().mapNotNull { r ->
                    r.averageMs?.let { r.command to it }
                }.toMap())
            if(frozen.commands.any { result.samples[it]?.good!=true }) return null
            return result.copy(frozen=frozen)
        }
        fun report():String {
            val sorted=latency.sorted()
            fun percentile(p:Int)=if(sorted.isEmpty()) null else sorted[(sorted.size*p-1)/100]
            return "mixed durationMs=$elapsed packs=$packs/$cycles packsPerSec=${rate(packs)} " +
                "readsPerSec=${rate(latency.size)} valuesPerSec=${rate(values)} medianMs=${percentile(50)} " +
                "p95Ms=${percentile(95)} workloadMs=$work supportAndGapMs=${elapsed-work} " +
                "supportReads=$supportReads supportMs=$supportMs supportFailures=$supportFailures workerGapMs=${(elapsed-work-supportMs).coerceAtLeast(0L)} " +
                "core=${core.map { it.command }} background=${background.map { it.command }} " +
                "attempts=$attempts failures=$failures managementMaxGapMs=$maxManagementGap"
        }
    }

    class Run(private val baseline: Map<String,Long?>) {
        private var list=emptyList<ProbeTarget>()
        private var index=0
        private var bursts=0
        private val results=mutableListOf<Result>()
        private val samples=mutableListOf<List<Reading>>()
        private var since: Long?=null
        var completedProfile:BundleProfile?=null
            private set
        var mixed: Mixed?=null
            private set

        var calibrationDemand:List<ProbeTarget>?=null
        var isolatedProfile:BundleProfile?=null
            private set
        private fun beginMixed(log:(String)->Unit) {
            // Short standalone decoder tests have no performance workload.
            if (list.none { it.command=="010C0D" }) {
                show(this,Screen(false,"Complete",index,list.size,results.toList()))
                return
            }
            val demand=calibrationDemand
            isolatedProfile=BundleProfile.from(results,emptyMap(),"")
            val measured=requireNotNull(isolatedProfile)
            val candidate=if (demand==null) Mixed.qualified(list,results) else
                Mixed.calibrated(measured,list,demand,emptySet())
            val next=if(candidate?.fourBundle==true || demand==null) candidate
                else preferredSplit(measured,demand) ?: candidate
            mixed=next
            if (next==null) {
                log("mixed status=SKIPPED reason=Insufficient qualified core or background reads")
                show(this,Screen(false,"Complete",index,list.size,results.toList(),"Mixed test skipped · Missing qualified core or background reads"))
            } else {
                log("mixed status=START core=${next.core.map { it.command }} background=${next.background.map { it.command }}")
                show(this,Screen(true,"Mixed workload · 0 / 30 s",index,list.size,results.toList()))
            }
        }
        private fun preferredSplit(profile:BundleProfile,demand:List<ProbeTarget>):Mixed? {
            val seed=requireNotNull(BundleProfile.baseline.frozen)
            // When all five real requests pass isolation, benchmark the owner-approved
            // compact split as a workload, rather than choosing many cheap isolated reads.
            if(!demand.any { it.command=="221C1B" } || !demand.any { it.command=="22199A" }) return null
            val resolved=seed.resolve(list,profile.samples) ?: return null
            val covered=(resolved.first+resolved.second).flatMap { it.coveredIds }.toSet()
            if(demand.any { it.names.size==1 && it.targetMs>0 && it.command !in covered }) return null
            return Mixed.calibrated(profile.copy(frozen=seed),list,demand,emptySet())
        }
        fun finishMixed(rows:List<Reading>,moving:Boolean,start:Long,end:Long,log:(String)->Unit,
                        extraReads:Int=0,extraMs:Long=0L,extraFailures:Int=0) {
            val m=mixed ?: return
            if (run!==this) return
            if (!moving || rows.isEmpty()) { m.pause(); return }
            m.record(start,end,rows,extraReads,extraMs,extraFailures)
            val more=m.elapsed<Mixed.DURATION
            if (!more) log(m.report())
            synchronized(PidPerformance) {
                if (run!==this) return
                if (!more) {
                    completedProfile=m.calibration(results)
                    // A four-bundle run that misses cadence or rejects the new GM route is not a reason to
                    // throw away all the isolated measurements. Qualify the fastest
                    // split plan as a second workload before replacing production.
                    val demand=calibrationDemand
                    if (completedProfile==null && m.shouldTestSplit() && demand!=null) {
                        val measured=BundleProfile.from(results,emptyMap(),"split candidate")
                        val split=preferredSplit(measured,demand) ?: Mixed.calibrated(measured,list,demand,emptySet())
                        if (split!=null && !split.fourBundle) {
                            mixed=split
                            log("mixed status=RETRY_SPLIT reason=Weighted cadence or GM route failure core=${split.core.map { it.command }} background=${split.background.map { it.command }}")
                            show(this,Screen(true,"Mixed split workload · 0 / 30 s",index,list.size,results.toList()))
                            return
                        }
                    }
                }
                val caption=if(!more && completedProfile==null) "Plan unchanged · "+m.summary else m.summary
                show(this,Screen(more,if (more) "Mixed workload · ${m.elapsed/1000} / 30 s" else "Complete",
                    index,list.size,results.toList(),caption,if(more) emptyList() else m.scheduleRows()))
            }
        }
        fun next(targets: List<ProbeTarget>,moving: Boolean,now: Long,log: (String)->Unit = {}): ProbeTarget? {
            if (run!==this) return null
            val began=since ?: now.also { since=it }
            if (now-began>600000L) { stop("Timed out"); return null }
            if (!moving) {
                mixed?.pause()
                show(this,Screen(true,"Waiting for motion",index,list.size,results.toList()))
                return null
            }
            if (list.isEmpty()) list=targets.toList()
            if (list.isEmpty() || list.toSet()!=targets.toSet()) {
                stop("PID selection changed"); return null
            }
            mixed?.let { return it.current }
            while (index<list.size) {
                val skipped=list[index]
                val reason=skipped.skipped ?: break
                results.add(Result(skipped.command,skipped.label,0,0,null,null,null,0,null,null,reason))
                log("batch=${skipped.command} status=SKIPPED reason=$reason attempts=0")
                index++
            }
            if (index==list.size) {
                beginMixed(log)
                return mixed?.current
            }
            val target=list[index]
            show(this,Screen(true,"${target.label} · ${bursts+1}/3",index+1,list.size,results.toList()))
            return target
        }
        fun finish(rows: List<Reading>,moving: Boolean,log: (String)->Unit) {
            if (!moving || run!==this || rows.isEmpty()) return
            samples.add(rows)
            if (++bursts<3) return
            val target=list[index]
            val all=samples.flatten()
            val costs=all.filter { it.values!=null }.map { it.ms }.sorted()
            val gaps=samples.flatMap { burst -> burst.filter { it.values!=null }.zipWithNext { a,b -> b.at-a.at } }
            fun List<Long>.meanMs()=if(isEmpty()) null else (average()+0.5).toLong()
            val median=if(costs.isEmpty()) null else (costs[(costs.size-1)/2]+costs[costs.size/2])/2
            val p95=costs.getOrNull((costs.size*95-1)/100)
            val members=target.memberIds
            var detail = ""
            val comparison = if (members.size>1) {
                val singleTimes=members.mapNotNull { id ->
                    results.firstOrNull { it.command==id && it.ok==it.attempts }?.median
                }
                val separate=singleTimes.takeIf { it.size==members.size }?.sum()
                val split=if (target.command.startsWith("010C0D628E04"))
                    listOf("010C0D","01628E04").mapNotNull { cmd ->
                        results.firstOrNull { it.command==cmd && it.ok==it.attempts }?.median
                    }.takeIf { it.size==2 }?.sum() else null
                val wire=all.mapNotNull { if(it.values!=null) it.packet?.wireMs else null }.sorted()
                val wireMedian=if(wire.isEmpty()) null else (wire[(wire.size-1)/2]+wire[wire.size/2])/2
                val failures=all.filter { it.values==null }.groupingBy { it.packet?.reason ?: "Invalid" }.eachCount()
                val delta=if (median!=null && separate!=null && failures.isEmpty()) separate-median else null
                val route=target.gmPacket?.routeLabel ?: "Mode01"
                val frameCount=all.mapNotNull { it.packet?.frames?.takeIf { count -> count>0 } }.distinct()
                val example=all.firstOrNull { it.values==null }?.packet ?: all.first().packet
                detail = " batch=${target.command} members=$members route=$route frames=$frameCount ok=${costs.size}/${all.size} " +
                    "totalMedianMs=$median wireMedianMs=$wireMedian p95Ms=$p95 singlesSumMs=$separate savedMs=$delta " +
                    "splitABMs=$split savedVsSplitMs=${if(split!=null && median!=null && failures.isEmpty()) split-median else null} " +
                    "failures=$failures sample=${example?.raw.orEmpty()}"
                when {
                    failures.isNotEmpty() && costs.isNotEmpty() -> "Partial"
                    failures.keys.firstOrNull() in listOf("NRC 31","NRC 11","NRC 12") &&
                        failures.size==1 -> "Unsupported"
                    failures.isNotEmpty() -> failures.keys.first()
                    delta==null -> "No baseline"
                    delta>0 -> "Save $delta ms"
                    delta<0 -> "+${-delta} ms"
                    else -> "Equal"
                }
            } else if (costs.isEmpty()) all.first().packet?.reason ?: "No valid reply" else null
            for ((i,name) in target.names.withIndex()) {
                val id=members.getOrNull(i) ?: target.command
                val changes=mutableListOf<Long>()
                var count=0
                // Never measure through a pause, failed response, fuel slice or stop.
                for (burst in samples) {
                    var previous: Double?=null
                    var changedAt: Long?=null
                    for (row in burst) {
                        val v=row.values?.getOrNull(i)
                        if (v==null) changedAt=null
                        else if (previous!=null && previous!=v) {
                            count++
                            changedAt?.let { changes.add(row.at-it) }
                            changedAt=row.at
                        }
                        previous=v
                    }
                }
                val result=Result(target.command,name,costs.size,all.size,median,p95,gaps.meanMs(),count,changes.meanMs(),baseline[id],comparison)
                results.add(result)
                log("pid=$id $result" + if (i==0) detail else "")
            }
            index++; bursts=0; samples.clear()
            if (index==list.size) beginMixed(log)
            else show(this,Screen(true,"Next request",index,list.size,results.toList()))
        }
    }
}
