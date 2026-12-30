package com.aatorque.stats

import com.aatorque.stats.NativeObd.Pid

/** Live targets and test-only probes share a reading format, not a demand list. */
internal data class ProbeTarget(val command: String, val names: List<String>, val standard: List<Pid> = emptyList(),
                               val enhanced: String? = null, val targetMs: Long = 1000L,
                               val gmPacket: GmPacketProbe? = null, val skipped: String? = null) {
    val memberIds get() = gmPacket?.fields?.map { it.request } ?: standard.map { it.command }
    val label get() = gmPacket?.title ?: if (names.size == 1) names.first() else "Batch " + command
    companion object {
        private val groups = listOf(
            listOf(Pid.RPM,Pid.SPEED), listOf(Pid.ACTUAL,Pid.FRICTION,Pid.LOAD),
            listOf(Pid.PEDAL,Pid.THROTTLE,Pid.TIMING), listOf(Pid.MAF,Pid.RUNTIME),
            listOf(Pid.COOLANT,Pid.FUEL), listOf(Pid.COOLANT,Pid.FUEL,Pid.INTAKE)
        )
        private val gmSignals = mapOf(
            "221C1B" to "engine.oil_pressure", "221154" to "engine.oil_temp",
            "22199A" to "transmission.gear", "221940" to "transmission.temperature",
            "22005E" to NativeTrip.rateId, "22009D" to "fuel.mass_rate"
        )

        // Only the diagnostic run sees these dependencies. Obtain all baselines
        // before any packets, even when the production planner already has a pair.
        fun benchmarkPlan(active: List<ProbeTarget>, graph: CalculationPlan, gm: GmAcquisition?,
                          protocol: Int): List<ProbeTarget> {
            val (individual,existing)=active.partition { it.names.size==1 }
            val singles=individual.associateBy { it.command }.toMutableMap()
            val batches=mutableListOf<ProbeTarget>()
            for (group in groups) {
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
                val ids = plan.gmDemand + listOfNotNull(NativeTrip.rateId.takeIf { fuel != null },
                    "fuel.mass_rate".takeIf { plan.needsAfr })
                for (id in ids) {
                    val cmd = gm.commandFor(id) ?: continue
                    val label = when(id) {
                        NativeTrip.rateId -> "ECU fuel rate"
                        "fuel.mass_rate" -> "Fuel mass flow"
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

/** Rolling physical reply times. Never infer sensor changes from receipt timestamps. */
internal class ReplyMeter {
    data class Row(val command: String, val name: String, val interval: Double?, val response: Long?,
                   val age: Long?, val status: String, val replies: Int, val failures: Int) {
        val hz get() = interval?.takeIf { it > 0 }?.let { 1000.0/it }
    }
    private data class Attempt(val at: Long,val cost: Long,val error: String?)
    private val history = linkedMapOf<String,java.util.ArrayDeque<Attempt>>()
    private var targets = emptyList<ProbeTarget>()
    private val requests = mutableMapOf<String,List<String>>()
    fun configure(plan: List<ProbeTarget>) {
        targets=plan.filter { it.names.size==1 }
        val keys=targets.map { it.command }.toSet()
        history.keys.retainAll(keys)
        requests.clear()
        targets.forEach { requests[it.command]=listOf(it.command) }
        plan.filter { it.names.size>1 }.forEach { t -> requests[t.command]=t.standard.map { it.command } }
    }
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
        val interval=if(good.size<2) null else (good.last().at-good.first().at).toDouble()/(good.size-1)
        val age=q?.lastOrNull { it.error==null && it.at<=now }?.let { now-it.at }
        val status=when {
            q==null -> "Awaiting"
            window.isEmpty() -> "No requests"
            window.last().error != null -> requireNotNull(window.last().error)
            target.targetMs == 0L -> "Session"
            age != null && age > 2000L -> "Expired"
            age != null && age > target.targetMs -> "Overdue"
            else -> "Responding"
        }
        Row(target.command,target.label,interval,good.map { it.cost }.sorted().let { if(it.isEmpty()) null else
            (it[(it.size-1)/2]+it[it.size/2])/2 },age,status,good.size,window.size-good.size)
    }
}

/** One worker owns accumulation. UI reads immutable snapshots and can revoke a run. */
internal object PidPerformance {
    data class Result(val command: String,val name: String,val ok: Int,val attempts: Int,
                      val median: Long?,val p95: Long?,val interval: Long?,val changes: Int,
                      val changeInterval: Long?,val normal: Long?,val comparison: String? = null)
    data class Screen(val active: Boolean=false,val message: String="Ready",val index: Int=0,
                      val count: Int=0,val results: List<Result> = emptyList())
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
    @Synchronized private fun show(owner: Run, next: Screen) {
        if (run!==owner) return
        screen=next
        if (!next.active) run=null
    }
    class Run(private val baseline: Map<String,Long?>) {
        private var list=emptyList<ProbeTarget>()
        private var index=0
        private var bursts=0
        private val results=mutableListOf<Result>()
        private val samples=mutableListOf<List<Reading>>()
        private var since: Long?=null
        fun next(targets: List<ProbeTarget>,moving: Boolean,now: Long,log: (String)->Unit = {}): ProbeTarget? {
            if (run!==this) return null
            val began=since ?: now.also { since=it }
            if (now-began>600000L) { stop("Timed out"); return null }
            if (!moving) {
                show(this,Screen(true,"Waiting for motion",index,list.size,results.toList()))
                return null
            }
            if (list.isEmpty()) list=targets.toList()
            if (list.isEmpty() || list.toSet()!=targets.toSet()) {
                stop("PID selection changed"); return null
            }
            while (index<list.size) {
                val skipped=list[index]
                val reason=skipped.skipped ?: break
                results.add(Result(skipped.command,skipped.label,0,0,null,null,null,0,null,null,reason))
                log("batch=${skipped.command} status=SKIPPED reason=$reason attempts=0")
                index++
            }
            if (index==list.size) {
                show(this,Screen(false,"Complete",index,list.size,results.toList()))
                return null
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
                val wire=all.mapNotNull { if(it.values!=null) it.packet?.wireMs else null }.sorted()
                val wireMedian=if(wire.isEmpty()) null else (wire[(wire.size-1)/2]+wire[wire.size/2])/2
                val failures=all.filter { it.values==null }.groupingBy { it.packet?.reason ?: "Invalid" }.eachCount()
                val delta=if (median!=null && separate!=null && failures.isEmpty()) separate-median else null
                val route=when (target.gmPacket?.routed) { true -> "ECM"; false -> "Auto"; null -> "Mode01" }
                val frameCount=all.mapNotNull { it.packet?.frames?.takeIf { count -> count>0 } }.distinct()
                val example=all.firstOrNull { it.values==null }?.packet ?: all.first().packet
                detail = " batch=${target.command} members=$members route=$route frames=$frameCount ok=${costs.size}/${all.size} " +
                    "totalMedianMs=$median wireMedianMs=$wireMedian p95Ms=$p95 singlesSumMs=$separate savedMs=$delta " +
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
            val more=index<list.size
            show(this,Screen(more,if(more) "Next request" else "Complete",index,list.size,results.toList()))
        }
    }
}
