package com.aatorque.stats

import com.aatorque.stats.NativeObd.Pid

/** Only active, compatible Mode 01 inputs can share a request. One CAN frame
 * carries seven application bytes, including 41 and each echoed PID. */
internal object NativePackets {
    fun plan(inputs: Collection<Pid>): List<List<Pid>> {
        val packets = mutableListOf<MutableList<Pid>>()
        for (pid in inputs.distinct().sortedBy { it.bytes }) {
            if (!pid.command.startsWith("01") || pid.bytes !in 1..5) continue
            val slot = packets.firstOrNull { row -> row.sumOf { it.bytes + 1 } + pid.bytes + 1 <= 6 }
                ?: mutableListOf<Pid>().also { packets.add(it) }
            slot.add(pid)
        }
        return packets.filter { it.size > 1 }
    }

    fun command(pids: List<Pid>) = "01" + pids.joinToString("") { it.command.takeLast(2) }
    fun decode(pids: List<Pid>, payload: String, graph: CalculationPlan): Map<Pid,Double>? {
        if (!payload.startsWith("41") || payload.any { it !in "0123456789ABCDEF" }) return null
        var i = 2
        val values = linkedMapOf<Pid,Double>()
        for (pid in pids) {
            if (!payload.startsWith(pid.command.takeLast(2), i)) return null
            i += 2
            if (i + pid.bytes*2 > payload.length) return null
            val bytes = IntArray(pid.bytes) { j -> payload.substring(i+j*2,i+j*2+2).toInt(16) }
            values[pid] = graph.signals[pid]?.decode(bytes) ?: return null
            i += pid.bytes * 2
        }
        return values.takeIf { i == payload.length }
    }
}

internal class AcquisitionRules(source: String) {
    data class Rule(val group: String, val period: Long, val batch: Boolean)
    val entries = source.trim().lines().drop(1).associate {
        val (id,group,period,batch) = it.split('|')
        id to Rule(group,period.toLong(),batch=="yes")
    }
    fun packets(graph: CalculationPlan, active: Collection<Pid>) =
        active.filter { pid -> graph.signals[pid]?.let { entries[it.id]?.batch } == true }
            .groupBy { entries.getValue(graph.signals.getValue(it).id).group }
            .values.flatMap { NativePackets.plan(it) }
}

/** Counts distinct successful acquisition times. No value-change test. */
internal class NativeRates(private val rules: AcquisitionRules) {
    data class Row(val name: String, val target: Double, val hz: Double?, val interval: Double?, val adaptive: Boolean)
    data class Snapshot(val rows: List<Row> = emptyList(), val fresh: Double? = null,
        val achieved: Double? = null, val alert: Boolean = false,
        val physical: List<ReplyMeter.Row> = emptyList(),
        val performanceGoal:Double=5.0,val minimumSets:Int=5,val calibrated:Boolean=false)
    companion object {
        @Volatile var latest = Snapshot()
        fun reset() { latest = Snapshot() }
    }
    val meter = ReplyMeter()
    private var fixedHz:Double?=null
    private var fixedPeriods:Map<String,Double> = emptyMap()
    private val minimumSets get()=(fixedHz?.toInt() ?: 5).coerceAtLeast(1)
    fun setPlan(plan:PidPerformance.Mixed?,hz:Double?,graph:CalculationPlan,now:Long) {
        val valid=hz?.takeIf { it.isFinite() && it>0 }
        val periods=if(plan!=null && valid!=null) {
            val frequencies=mutableMapOf<String,Double>()
            for(t in plan.core+plan.background) for(id in t.coveredIds)
                frequencies[id]=(frequencies[id] ?: 0.0)+
                    if(t in plan.core) valid else valid/plan.background.size
            frequencies.mapValues { 1000.0/it.value }
        } else emptyMap()
        meter.setPeriods(periods)
        val bySignal=periods.mapNotNull { (cmd,period) ->
            val signal=graph.signals.entries.firstOrNull { it.key.command==cmd }?.value?.id
                ?: (plan?.core.orEmpty()+plan?.background.orEmpty()).firstOrNull { it.command==cmd }?.enhanced
                ?: when(cmd) {
                    "221C1B" -> "engine.oil_pressure"; "221154" -> "engine.oil_temp"
                    "22199A" -> "transmission.gear"; "221940" -> "transmission.temperature"
                    "22005E" -> NativeTrip.rateId; else -> null
                }
            signal?.let { it to period }
        }.toMap()
        if(fixedHz==valid && fixedPeriods==bySignal) return
        fixedHz=valid; fixedPeriods=bySignal
        met=0; total=0
        resume(now)
    }
    private var binStart: Long? = null
    private var binCount = 0
    private fun score(time: Long) {
        val startAt=binStart ?: return
        val bins=(time-startAt)/1000L
        if (bins<=0L) return
        total+=bins.toInt()
        if (binCount>=minimumSets) met++
        binCount=0
        binStart=startAt+bins*1000L
    }
    private val samples = mutableMapOf<String,java.util.ArrayDeque<Long>>()
    private val pending = mutableSetOf<String>()
    private val groupStart = mutableMapOf<String,Long>()
    private var groups = emptyMap<String,Set<String>>()
    private var next = 0L
    private var met = 0
    private var total = 0
    private var bad = 0
    private var good = 0
    private var alert = false
    private var fresh = 0
    private var start = 0L
    private var last = 0L
    fun resume(now: Long) {
        meter.clear()
        binStart=null
        samples.clear()
        pending.clear()
        groups.keys.forEach { groupStart[it] = now }
        start=now; last=now; next=now+1000; fresh=0
        bad=0; good=0; alert=false
        latest = Snapshot(achieved=if(total>0) met*100.0/total else null,
            performanceGoal=fixedHz ?: 5.0,minimumSets=minimumSets,calibrated=fixedHz!=null)
    }

    fun configure(ids: Set<String>, now: Long) {
        val active = ids.filter { (rules.entries[it]?.period ?: 0L)>0L }
            .groupBy { rules.entries.getValue(it).group }.mapValues { it.value.toSet() }
        if (active == groups) return
        // Changing a dashboard's temperatures must not erase performance history.
        val unchanged = active.keys.filterTo(mutableSetOf()) { active[it] == groups[it] }
        samples.keys.retainAll(unchanged)
        pending.retainAll(unchanged.flatMap { active.getValue(it) }.toSet())
        groupStart.keys.retainAll(unchanged)
        active.keys.forEach { groupStart.putIfAbsent(it,now) }
        if (groups.isEmpty()) {
            reset()
            last=now; next=now+1000; fresh=0
        }
        if ("Performance" !in unchanged) {
            start=now; bad=0; good=0; alert=false
            binStart=null
        }
        groups = active
    }
    fun accept(ids: Collection<String>, now: Long) {
        fresh += ids.size
        pending.addAll(ids)
        for ((name,members) in groups) {
            if (!pending.containsAll(members)) continue
            pending.removeAll(members)
            val q=samples.getOrPut(name) { java.util.ArrayDeque<Long>() }
            if (q.peekLast()!=now) {
                q.addLast(now)
                if (name=="Performance") {
                    if (binStart==null) { binStart=now; binCount=0 }
                    score(now)
                    binCount++
                }
            }
            while (q.size>1 && q.peekFirst() < now-10000L) q.removeFirst()
        }
    }
    fun tick(now: Long, running: Boolean) {
        if (running) score(now) else binStart=null
        if (now<next) return
        val rows = groups.map { (name,ids) ->
            val q = samples[name]?.filter { it>now-10000L }.orEmpty()
            val avg = if (q.size>=2) (q.last()-q.first()).toDouble()/(q.size-1) else null
            val base = ids.maxOf { rules.entries.getValue(it).period }
            val measured=ids.mapNotNull { fixedPeriods[it] }.maxOrNull()
            val target = if (name=="Performance") fixedHz ?: 5.0 else 1000.0/(measured ?: base.toDouble())
            val age = now-groupStart.getValue(name)
            val hz=when {
                age<1000L -> null
                q.isEmpty() -> 0.0
                avg==null || avg<=0.0 -> null
                else -> 1000.0/avg
            }
            Row(name,target,hz,avg,false)
        }.sortedBy { if(it.name=="Performance") 0 else 1 }
        if (running && groups.containsKey("Performance") && now-start>=1000L) {
            val ok = (samples["Performance"]?.count { it>now-1000L } ?: 0)>=minimumSets
            if (ok) { good++; bad=0 } else { bad++; good=0 }
            if (bad>=10) alert=true
            if (good>=5) { alert=false }
        } else { bad=0; good=0; alert=false }
        latest=Snapshot(rows,fresh*1000.0/(now-last).coerceAtLeast(1L),
            if(total>0) met*100.0/total else null,alert,meter.rows(now),fixedHz ?: 5.0,minimumSets,fixedHz!=null)
        fresh=0; last=now; next=now+1000L
    }
}
