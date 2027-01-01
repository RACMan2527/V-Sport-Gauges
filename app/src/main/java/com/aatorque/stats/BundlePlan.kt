package com.aatorque.stats

/** Measurements never supply wire commands. Only the current reader's approved
 * targets may be selected, and routing restrictions are reapplied on every build. */
internal data class BundleProfile(val samples: Map<String,Cost>,val capacity:String,
                                 val frozen:Frozen?=null) {
    /** Exact qualified order and mixed-workload averages, never recomputed by live diagnostics. */
    data class Frozen(val core:List<String>,val background:List<String>,val hz:Double,val valuesHz:Double,
                      val averageMs:Map<String,Long> = emptyMap()) {
        val commands get()=core+background
        fun encode()=listOf(core.joinToString(","),background.joinToString(","),hz,valuesHz,
            averageMs.entries.joinToString(",") { (cmd,ms) -> "$cmd:$ms" }).joinToString("|")
        fun resolve(all:List<ProbeTarget>,samples:Map<String,Cost>):Pair<List<ProbeTarget>,List<ProbeTarget>>? {
            val approved=all.filter { it.skipped==null }.associateBy { it.command }
            if(commands.any { it !in approved || samples[it]?.good!=true }) return null
            return core.map { approved.getValue(it) } to background.map { approved.getValue(it) }
        }
        fun rate(t:ProbeTarget)=if(t.command in core) hz else hz/background.size
        companion object {
            fun decode(raw:String):Frozen {
                val a=raw.split('|')
                require(a.size==5)
                val core=a[0].split(','); val background=a[1].split(',')
                val hz=a[2].toDouble(); val values=a[3].toDouble()
                require(core.all { it.isNotBlank() } && background.all { it.isNotBlank() } &&
                    (core+background).distinct().size==core.size+background.size &&
                    hz.isFinite() && hz>0 && hz<=1000 && values.isFinite() && values>0 && values<=10000)
                val avg=if(a[4].isBlank()) emptyMap() else a[4].split(',').associate {
                    val b=it.split(':'); require(b.size==2 && b[0] in core+background)
                    val n=b[1].toLong(); require(n in 0L..600000L); b[0] to n
                }
                return Frozen(core,background,hz,values,avg)
            }
        }
    }
    // Legacy v1 profiles can be read, but all new tests store the exact tested sequence.
    val reportedHz get()=frozen?.hz ?: capacity.substringBefore(" packs/s").toDoubleOrNull()
    val reportedValuesHz get()=frozen?.valuesHz ?: capacity.substringBefore(" values/s").substringAfterLast(" ").toDoubleOrNull()

    /** Compare elapsed mixed-workload measurements, not an isolated maximum gap. */
    fun noSlowerThan(previous:BundleProfile):Boolean {
        val hz=reportedHz ?: return false
        val values=reportedValuesHz ?: return false
        val priorHz=previous.reportedHz ?: return true
        val priorValues=previous.reportedValuesHz ?: return true
        return hz+0.005>=priorHz && values+0.005>=priorValues
    }

    data class Cost(val ok:Int,val attempts:Int,val median:Long,val p95:Long,val mixedFailures:Int,
                    val changes:String,val reason:String) {
        val good get()=attempts>=3 && ok==attempts && mixedFailures==0 && median>0 && p95>=median
    }
    fun encode()=(listOf(if(frozen==null) "v1" else "v2",capacity)+listOfNotNull(frozen?.encode())+listOf(samples.entries.joinToString("\n") { (cmd,c) ->
        listOf(cmd,c.ok,c.attempts,c.median,c.p95,c.mixedFailures,c.changes,c.reason).joinToString("|")
    })).joinToString("\n")
    companion object {
        fun decode(raw:String?):BundleProfile?=runCatching {
            val lines=requireNotNull(raw).lines()
            require(lines.size in 3..512 && lines.first() in setOf("v1","v2"))
            val frozen=if(lines.first()=="v2") Frozen.decode(lines[2]) else null
            val start=if(frozen==null) 2 else 3
            val samples=lines.drop(start).associate { line ->
                val a=line.split('|')
                require(a.size==8 && (a[0].matches(Regex("[0-9A-F]{4,16}")) ||
                    a[0] in setOf("221C1B1154005E-AUTO","221C1B1154005E-PHYS")))
                val c=Cost(a[1].toInt(),a[2].toInt(),a[3].toLong(),a[4].toLong(),a[5].toInt(),a[6],a[7])
                require(c.ok in 0..c.attempts && c.attempts<=96 && c.mixedFailures>=0 &&
                    c.median in 0L..600000L && c.p95 in 0L..600000L)
                a[0] to c
            }
            require(samples.size==lines.size-start)
            require(frozen==null || frozen.commands.all { samples[it]?.good==true })
            BundleProfile(samples,lines[1],frozen)
        }.getOrNull()
        fun from(rows:List<PidPerformance.Result>,failures:Map<String,Int>,capacity:String)=
            BundleProfile(rows.groupBy { it.command }.mapValues { (cmd,items) ->
                val r=items.first()
                Cost(r.ok,r.attempts,r.median ?: 0L,r.p95 ?: 0L,failures[cmd] ?: 0,
                    items.joinToString(",") { it.changeInterval?.toString() ?: "-" },
                    if(r.ok==r.attempts && r.ok>0) "" else r.comparison.orEmpty().replace('|',' '))
            },capacity)
        // Escalade 2026-12-31 17:42 moving test (3.46.3): 103/103 complete cycles,
        // 3.41 cycles/s, 46.08 values/s; five-bundle live sequence then delivered
        // 3,403/3,403 complete cycles. Retain older isolated measurements for compatibility.
        val baseline by lazy {
            fun reading(n:Int,ms:Long,tail:Long)=Cost(n,n,ms,tail,0,"","")
            BundleProfile(mapOf(
                "0162" to reading(37,43,50),
                "018E" to reading(36,42,67),
                "010C" to reading(40,42,47),
                "0111" to reading(40,41,49),
                "012F" to reading(23,59,78),
                "010D" to reading(26,49,78),
                "0149" to reading(23,62,79),
                "0104" to reading(25,56,75),
                "010E" to reading(25,57,64),
                "0105" to reading(25,57,75),
                "011F" to reading(45,40,44),
                "0110" to reading(40,42,47),
                "221C1B" to reading(25,50,87),
                "22199A" to reading(24,53,80),
                "221940" to reading(23,58,83),
                "221154" to reading(25,51,76),
                "22005E" to reading(24,52,78),
                "010C0D" to reading(24,55,75),
                "01628E04" to reading(26,50,77),
                "01628E" to reading(50,20,44),
                "0149110E" to reading(58,20,48),
                "01491104" to reading(24,59,70),
                "01101F" to reading(45,28,44),
                "01052F" to reading(36,42,54),
                "010C0D628E04" to reading(18,77,106),
                "010C0D628E0449" to reading(21,74,84),
                "010C0D628E0410" to reading(17,82,128),
                "010C0D628E0411" to reading(18,79,124),
                "010C0D628E040E" to reading(17,87,105),
                "0149110E101F" to reading(19,77,92),
                "0149110E101F05" to reading(18,78,121),
                "0149110E052F" to reading(20,75,87),
                "014911101F052F" to reading(18,86,106),
                "01110E101F052F" to reading(18,78,99),
                "221C1B1154" to reading(24,50,78),
                "22199A1940" to reading(24,53,78),
                "221C1B1154005E" to reading(9,176,201),
                "014904" to reading(34,42,63)
            ),"3.41 packs/s · 13.63 reads/s · 46.08 values/s · 0 failed",
                Frozen(listOf("010C0D628E0449","221C1B1154","22199A1940"),
                    listOf("01110E101F052F","22005E"),3.41,46.08))
        }
        val core=listOf("010C","010D","0162","018E","0104")
    }

    // Compare complete alternatives within each small compatible family. A
    // single read remains available for new demand without a new calibration.
    fun choose(all:List<ProbeTarget>,active:List<ProbeTarget>,failed:Set<String>):Pair<List<ProbeTarget>,List<ProbeTarget>>? {
        // The stored wire sequence is authoritative, even after an individual missed reply.
        if(frozen!=null) return frozen.resolve(all,samples)
        val candidates=all.filter { it.skipped==null && it.command !in failed }
        val singles=candidates.filter { it.names.size==1 }.associateBy { it.command }
        val wanted=active.filter { it.names.size==1 }.map { it.command }.toSet()
        val qualifiedPackets=candidates.filter { it.names.size>1 && samples[it.command]?.good==true }
        // The new four-packet layout must pass the complete mixed workload,
        // not just isolated reads. A persisted older calibration cannot activate it.
        val triple="221C1B1154005E"
        val tripleOptions=qualifiedPackets.filter { t -> t.gmPacket?.command==triple || t.command==triple }
            .filter { t -> capacity.isBlank() || (capacity.contains("weighted four-bundle qualified") &&
                (capacity.contains("route=${t.command}") && (t.command!=triple || !capacity.contains("route=$triple-")) ||
                    !capacity.contains("route=") && t.command==triple)) }
        val tripleChoice=tripleOptions.minWithOrNull(compareBy<ProbeTarget>(
            { samples.getValue(it.command).median }, { samples.getValue(it.command).p95 },
            { if(it.gmPacket?.mode==GmPacketProbe.Route.AUTO) 0 else 1 }))
        val finalCommands=listOf("010C0D628E040E",tripleChoice?.command ?: triple,"22199A1940","014911101F052F")
        val exact=finalCommands.mapNotNull { cmd -> qualifiedPackets.firstOrNull { it.command==cmd } }
        // Compare full transaction costs, not the wire-only reply or bundle count.
        // A routed ECM triple may cost more than the qualified Auto oil pair
        // plus standalone fuel. Keep the faster complete split in that case.
        val combined=tripleChoice?.let { samples[it.command] }?.takeIf { it.good }
        val splitCosts=listOf(
            listOf("221C1B1154","22005E"),
            listOf("221C1B","221154","22005E")
        ).mapNotNull { commands ->
            if (commands.any { cmd -> candidates.none { it.command==cmd } }) return@mapNotNull null
            val costs=commands.mapNotNull { samples[it]?.takeIf { c -> c.good } }
            if (costs.size==commands.size) costs.sumOf { it.median } to costs.sumOf { it.p95 } else null
        }
        val fastestSplit=splitCosts.minWithOrNull(compareBy<Pair<Long,Long>>({ it.first },{ it.second }))
        val combinedCompetitive=combined!=null && (fastestSplit==null ||
            combined.median<fastestSplit.first ||
            (combined.median==fastestSplit.first && combined.p95<=fastestSplit.second))
        if (exact.size==4 && combinedCompetitive &&
            (capacity.isBlank() || capacity.contains("weighted four-bundle qualified")))
            return listOf(exact[0],exact[3]) to listOf(exact[1],exact[2])
        val packets=qualifiedPackets.filterNot { it.gmPacket?.command==triple || it.command==triple }
        fun members(t:ProbeTarget)=if(t.names.size==1) listOf(t.command) else t.memberIds
        fun best(ids:List<String>,mandatory:Boolean=false,alreadyCovered:Set<String> = emptySet()):List<ProbeTarget>? {
            val needed=ids.filter { mandatory || it in wanted }
            val options=packets.filter { t -> t.memberIds.all { (it in ids || it in alreadyCovered) && it in singles } }
            val memo=mutableMapOf<List<String>,List<ProbeTarget>?>()
            fun solve(left:List<String>):List<ProbeTarget>? {
                if (left.isEmpty()) return emptyList()
                if (left in memo) return memo[left]
                val first=left.first()
                val choices=options.filter { t -> first in t.memberIds && t.memberIds.none { it in needed && it !in left } } + listOfNotNull(singles[first]?.takeIf {
                    !mandatory || samples[first]?.good==true
                })
                val paths=choices.mapNotNull { t ->
                    solve(left-members(t).toSet())?.let { listOf(t)+it }
                }
                val chosen=paths.minWithOrNull(compareBy<List<ProbeTarget>>(
                    { path -> path.sumOf { t -> samples[t.command]?.takeIf { it.good }?.median ?: 600001L } },
                    { path -> path.sumOf { t -> samples[t.command]?.p95 ?: 600001L } },
                    { path -> path.sumOf { t -> members(t).size } },
                    { it.size }))
                memo[left]=chosen
                return chosen
            }
            return solve(needed)
        }
        // Select the fastest complete core. On equal timing prefer more demanded
        // values, then fewer requests. A sixth PID must earn its every-cycle slot.
        val standard=listOf("0149","0111","010E","0110","011F","0105","012F")
        val paths=mutableListOf<List<ProbeTarget>>()
        best(core,true)?.let { paths.add(it) }
        for (t in packets) {
            if (t.memberIds.containsAll(core) && t.memberIds.size==6 &&
                t.memberIds.last() in wanted && t.memberIds.all { it in singles }) paths.add(listOf(t))
        }
        val pair=best(listOf("0162","018E"),true)
        val speed=best(core.take(2),true)
        val load=packets.firstOrNull { it.command=="01491104" }
        if (speed!=null && pair!=null && load!=null && ("0149" in wanted || "0111" in wanted))
            paths.add(speed+pair+load)
        fun median(path:List<ProbeTarget>) = path.sumOf { samples.getValue(it.command).median }
        val fastest=paths.minWithOrNull(compareBy<List<ProbeTarget>>(
            { median(it) },
            { path -> path.sumOf { samples.getValue(it.command).p95 } },
            { path -> -path.flatMap(::members).count { it in wanted } },
            { it.size })) ?: return null
        // Pedal is the APL trigger input. Give the owner-approved six-PID pack
        // a narrow, measured 5 ms median allowance, never an unqualified slot.
        val fast=paths.firstOrNull { path ->
            path.singleOrNull()?.command=="010C0D628E0449" && median(path)<=median(fastest)+5L
        } ?: fastest
        val gm=listOf("221C1B","221154","22005E")
        val trans=listOf("22199A","221940")
        fun priorityRead(ids:List<String>):ProbeTarget? {
            val id=ids.first()
            val choices=packets.filter { id in it.memberIds && it.memberIds.all { key -> key in ids && key in singles } } +
                listOfNotNull(singles[id]?.takeIf { samples[id]?.good==true })
            val fastest=choices.minWithOrNull(compareBy<ProbeTarget>(
                { samples.getValue(it.command).median }, { samples.getValue(it.command).p95 },
                { -members(it).count { key -> key in wanted } }, { members(it).size })) ?: return null
            // The measured oil pair removes a separate thermal request at
            // effectively the same pressure latency. Retain single gear policy.
            if (id=="22199A") choices.firstOrNull { it.command=="22199A1940" }?.let { return it }
            return choices.firstOrNull { t -> t.command=="221C1B1154" &&
                "221154" in wanted && samples.getValue(t.command).median<=samples.getValue(fastest.command).median+10L
            } ?: fastest
        }
        val priority=fast+listOf(gm,trans).filter { it.first() in wanted }.map { priorityRead(it) ?: return null }
        val covered=priority.flatMap(::members).toSet()
        // A previously covered pedal may repeat in a qualified C+E packet;
        // don't force separate throttle/timing reads just to avoid that overlap.
        val background=(listOf(best(standard-covered,alreadyCovered=covered.intersect(standard.toSet())),
            best(gm-covered),best(trans-covered)).flatMap { it ?: return null }).sortedBy { t ->
            members(t).mapNotNull { singles[it]?.targetMs }.minOrNull() ?: 1000L
        }
        return if(background.isEmpty()) null else priority to background
    }
}

/** Select supplemental requests only for uncovered deadlines. A previously
 * qualified group earns a support slot only when its total measured cost
 * is no greater than the separate required reads. Never advance the rotation. */
internal object BundleSupport {
    fun choose(due:Collection<String>,background:List<ProbeTarget>,singles:Map<String,ProbeTarget>,
               measured:BundleProfile?,attempted:Set<String>):List<ProbeTarget> {
        val costs=measured?.samples.orEmpty()
        val pending=due.filterTo(linkedSetOf()) { it !in attempted && it in singles }
        val selected=mutableListOf<ProbeTarget>()
        while(pending.isNotEmpty()) {
            val first=pending.first()
            val group=background.filter { t ->
                t.skipped==null && t.names.size>1 && first in t.coveredIds &&
                    t.coveredIds.all { it in singles }
            }.mapNotNull { t ->
                val cost=costs[t.command]?.takeIf { it.good } ?: return@mapNotNull null
                val members=t.coveredIds.filter { it in pending }
                val singleCosts=members.mapNotNull { id -> costs[id]?.takeIf { it.good } }
                if(singleCosts.size!=members.size) return@mapNotNull null
                val saving=singleCosts.sumOf { it.median }-cost.median
                if(saving<0 || (saving==0L && members.size==1 &&
                        cost.p95>singleCosts.single().p95)) null else Triple(t,saving,members.size)
            }.maxWithOrNull(compareBy<Triple<ProbeTarget,Long,Int>>({ it.second },{ it.third }))?.first
            val next=group ?: singles.getValue(first)
            selected.add(next)
            pending.removeAll(next.coveredIds.toSet())
        }
        return selected
    }
}

internal object BundleStatus {
    data class Row(val slot:String,val command:String,val members:String,val time:String,val status:String)
    data class Snapshot(val title:String="Waiting for live rotation",val caption:String="",
                        val rows:List<Row> = emptyList())
    @Volatile var current=Snapshot()
    fun missed(command:String,count:Int) {
        val prior=current
        current=prior.copy(rows=prior.rows.map { row ->
            if (row.command==command) row.copy(status="Missed ×$count") else row
        })
    }
    fun publish(plan:PidPerformance.Mixed,profile:BundleProfile?,failed:Set<String>,inventory:List<ProbeTarget>) {
        val rows=mutableListOf<Row>()
        val letters=mapOf("010C0D" to "A","01628E04" to "B","0149110E" to "C",
            "01101F" to "D","01052F0F" to "E","01052F" to "E",
            "22005E009D" to "GM-A","221C1B1154" to "GM-B","22199A1940" to "GM-C","221C1B1154005E" to "GM-D")
        fun add(slot:String,t:ProbeTarget,excluded:Boolean=false) {
            val cost=profile?.samples?.get(t.command)
            val time=if(cost!=null && cost.median>0) "${cost.median} / ${cost.p95}" else "—"
            val status=when {
                t.command in failed -> "Fallback"
                excluded && cost?.mixedFailures!=null && cost.mixedFailures>0 -> "Mixed error"
                excluded -> cost?.reason?.ifBlank { "Unqualified" } ?: "Unavailable"
                profile==null -> "Fixed"
                profile===BundleProfile.baseline && cost!=null -> "Dec 31"
                cost?.good==true -> "Measured"
                else -> "Single"
            }
            val order=letters[t.command]?.takeIf { !excluded && profile===BundleProfile.baseline }
                ?.let { if (it.startsWith("GM") && !slot.startsWith("Core")) it else slot.substringBefore(' ')+" "+it } ?: slot
            val names=if(t.standard.size>=5) t.standard.joinToString(" ") { it.command.drop(2) } else t.names.joinToString(" + ")
            val label=if(!excluded && t.command=="010C0D628E040E") "Performance"
                else if(!excluded && t.gmPacket?.command=="221C1B1154005E") "GM Oil/Fuel"
                else if(!excluded && t.command=="22199A1940" && profile?.capacity?.contains("four-bundle qualified")==true) "GM Transmission"
                else if(!excluded && t.command=="014911101F052F") "Engine Mgmt"
                else if(!excluded && t.command.startsWith("010C0D628E04"))
                if(t.standard.size==5) "Core AB" else "AB + "+t.standard.last().command.drop(2)
                else order
            rows.add(Row(label,t.command,names,time,status))
        }
        plan.core.forEachIndexed { i,t -> add("Core ${i+1}",t) }
        plan.background.forEachIndexed { i,t -> add("Rot. ${i+1}",t) }
        inventory.filter { it.command in failed || it.names.size>1 && profile?.samples?.get(it.command)?.good==false }
            .distinctBy { it.command }.forEach { add("Out",it,true) }
        current=Snapshot(when { profile==null -> "Fixed rotation"; profile===BundleProfile.baseline -> "Measured fallback"; else -> "Calibrated rotation" },
            if (failed.isNotEmpty()) "Fallback active · See excluded requests below" else profile?.capacity ?: "Run PID Performance Test to calibrate",rows)
    }
}
