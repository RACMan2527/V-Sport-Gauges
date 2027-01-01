package com.aatorque.stats

import com.aatorque.stats.obd.ReadOnlyGuard
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class GmPacketProbeTest {
    private fun asset(path:String) = listOf("src/main/assets/","app/src/main/assets/")
        .map { File(it+path) }.first { it.isFile }.readText()
    private val catalog = EscaladeCandidates.load(asset(EscaladeCandidates.DATA),asset(EscaladeCandidates.CASES))
    private val packets = GmPacketProbe.available(catalog,true).associateBy { it.command }
    private val fuel = packets.getValue("221C1B1154005E")
    private val first = "142AF111100B621C1B641154"
    private val last = "142AF111218C005E00FFAAAA"

    @Test fun onlyApprovedRequestsAndIndependentBaselines() {
        assertEquals(setOf("221C1B1154","22199A1940","221C1B1154005E"),packets.keys)
        packets.keys.forEach { assertTrue(ReadOnlyGuard.allowed(it)) }
        listOf("221C1B207E","22199A20D0","22005E009D00","221C1B1154\r04","2E1C1B1154")
            .forEach { assertFalse(ReadOnlyGuard.allowed(it)) }
        val graph=CalculationPlan(UniversalPidCatalog.parse(asset(UniversalPidCatalog.ASSET)),emptyList())
        val plan=ProbeTarget.benchmarkPlan(emptyList(),graph,GmAcquisition(catalog,true,true),7)
        assertEquals(packets.keys,plan.mapNotNull { it.gmPacket?.command }.toSet())
        assertEquals(plan.size,plan.distinctBy { it.command }.size)
        for ((index,target) in plan.withIndex()) {
            assertNull(target.command,target.skipped)
            if (target.names.size>1) for (id in target.memberIds)
                assertTrue(id,plan.take(index).any { it.command==id })
        }
    }

    @Test fun unavailableRoutesAreReportedWithoutSendingCommands() {
        val graph=CalculationPlan(UniversalPidCatalog.parse(asset(UniversalPidCatalog.ASSET)),emptyList())
        val blocked=ProbeTarget.benchmarkPlan(emptyList(),graph,GmAcquisition(catalog,true,false),7)
            .filter { it.skipped!=null }
        assertEquals(setOf("221C1B1154005E"),blocked.map { it.command }.toSet())
        val logs=mutableListOf<String>()
        PidPerformance.start()
        try {
            assertNull(PidPerformance.run!!.next(blocked,true,1000L) { logs.add(it) })
            assertEquals("Complete",PidPerformance.screen.message)
            assertEquals(1,logs.count { "status=SKIPPED" in it })
            assertTrue(PidPerformance.screen.results.all { it.attempts==0 && it.comparison=="Route off" })
        } finally { PidPerformance.stop("cleanup") }
    }

    @Test fun twoSingleFramePairsRejectMissingDuplicateAndWrongResponders() {
        val trans=packets.getValue("22199A1940")
        val reply="18DAF1180762199A06194079"
        assertEquals(listOf(6.0,81.0),trans.decode(reply).values)
        assertNull(trans.decode(reply.replace("F118","F111")).values)
        assertNull(trans.decode(reply+"\r"+reply).values)
        assertNull(trans.decode(reply.dropLast(2)).values)
        assertNull(trans.decode(reply.replace("9A06","9AFF")).values)
        assertNull(trans.decode(reply.replace("9A06","9A0B")).values)
        assertEquals("NRC 31",trans.decode("18DAF118037F2231").reason)
        val oil=packets.getValue("221C1B1154")
        val values=oil.decode("18DAF11107621C1B6411548C").values!!
        assertEquals(58.015,values[0],0.0001)
        assertEquals(100.0,values[1],0.0)
    }

    @Test fun reassembleOilAndVolumetricFuelWithCorrectWidthsAndPadding() {
        val response=fuel.decode(first+"\r"+last)
        assertEquals(2,response.frames)
        assertEquals(58.015,response.values!![0],0.0001)
        assertEquals(100.0,response.values!![1],0.0001)
        assertEquals(12.75,response.values!![2],0.0001)
        assertEquals(response.values,fuel.decode(first+" "+last.dropLast(4)).values)
    }

    @Test fun noPartialValuesOrCrossTransactionReassembly() {
        for (raw in listOf(first,last,first+"\r"+last.replace("1121","1122"),
            first+"\r"+last.replace("F111","F118"),first+"\r"+last.dropLast(8),
            first.replace("100B","100A")+"\r"+last,first+"\r"+last.replace("005E","005D"),
            first+"\r"+last+"\r"+last,"NO DATA","TIMEOUT","142AF111037F2278"))
            assertNull(raw,fuel.decode(raw).values)
    }

    @Test fun distinguishRouteCostAndNeverContinueOnFailedRestore() {
        val calls=mutableListOf<String>()
        var now=0L
        val result=fuel.measure({now}) { cmd ->
            calls.add(cmd)
            now+=if(cmd==fuel.command) 45L else 10L
            if (cmd==fuel.command) first+"\r"+last else "OK"
        }
        assertEquals(45L,result.wireMs!!)
        assertEquals(145L,now)
        assertEquals(listOf("ATFCSM0","ATCRA","ATCP18","ATSHDB33F1"),calls.takeLast(4))
        try {
            fuel.measure({now}) { if (it=="ATCP18") "?" else "OK" }
            fail("failed restore must reconnect")
        } catch (_: GmAcquisition.FuelRouteRestoreException) {}
    }

    @Test fun autoAndPhysicalUseOneAndThreeCommandsAndRejectIncompletePackets() {
        val raw=(first+"\r"+last).replace("142AF111","18DAF111")
        for (mode in listOf(GmPacketProbe.Route.AUTO,GmPacketProbe.Route.PHYSICAL)) {
            val probe=fuel.copy(mode=mode)
            val sent=mutableListOf<String>(); var now=0L
            val r=probe.measure({ now }) { cmd ->
                assertTrue(ReadOnlyGuard.allowed(cmd)); sent.add(cmd)
                now+=if(cmd==fuel.command) 75 else 10
                if(cmd==fuel.command) raw else "OK"
            }
            assertEquals(2,r.frames); assertEquals(75L,r.wireMs!!)
            assertEquals(58.015,r.values!![0],0.0001)
            assertEquals(100.0,r.values!![1],0.0001)
            assertEquals(12.75,r.values!![2],0.0001)
            assertNull(probe.decode(raw.replace("18DAF11121","18DAF11821")).values)
            assertNull(probe.decode(raw.substringBefore('\r')).values)
            assertEquals(if(mode==GmPacketProbe.Route.AUTO) listOf(fuel.command) else
                listOf("ATSHDA11F1",fuel.command,"ATSHDB33F1"),sent)
            assertFalse(ReadOnlyGuard.allowed(probe.key))
        }
        val phys=fuel.copy(mode=GmPacketProbe.Route.PHYSICAL)
        try {
            phys.measure({ 0L }) { if(it=="ATSHDB33F1") "?" else if(it==fuel.command) raw else "OK" }
            fail("Physical restore failure must reconnect")
        } catch (_:GmAcquisition.FuelRouteRestoreException) {}
    }

    @Test fun lowOverheadRouteNeedsItsOwnMeasurementAndMixedQualification() {
        val graph=CalculationPlan(UniversalPidCatalog.parse(asset(UniversalPidCatalog.ASSET)),emptyList())
        val all=ProbeTarget.benchmarkPlan(emptyList(),graph,GmAcquisition(catalog,true,true),7)
        val seed=BundleProfile.baseline
        val demand=all.filter { it.names.size==1 && seed.samples[it.command]?.good==true }
        val split=requireNotNull(seed.choose(all,demand,emptySet()))
        assertTrue(split.first.any { it.command=="221C1B1154" })
        assertTrue(split.second.any { it.command=="22005E" })
        val auto=fuel.copy(mode=GmPacketProbe.Route.AUTO).key
        val phys=fuel.copy(mode=GmPacketProbe.Route.PHYSICAL).key
        val cost=BundleProfile.Cost(20,20,75,95,0,"","")
        val measured=BundleProfile(seed.samples+mapOf(auto to cost,phys to cost.copy(median=95,p95=115)),"")
        val next=requireNotNull(measured.choose(all,demand,emptySet()))
        assertEquals(auto,next.second.first().command)
        val qualified=measured.copy(capacity="weighted four-bundle qualified route=$auto")
        assertEquals(qualified,BundleProfile.decode(qualified.encode()))
        assertEquals(auto,requireNotNull(qualified.choose(all,demand,emptySet())).second.first().command)
        val failed=requireNotNull(qualified.choose(all,demand,setOf(auto)))
        assertTrue(failed.first.any { it.command=="221C1B1154" })
        assertTrue(failed.second.any { it.command=="22005E" })
        assertFalse((failed.first+failed.second).any { it.gmPacket?.command==fuel.command })
        val rejected=measured.copy(samples=measured.samples+(auto to cost.copy(ok=19)))
        assertEquals(phys,requireNotNull(rejected.choose(all,demand,emptySet())).second.first().command)
    }

    @Test fun movingProtocolSevenRunTestsNewPacketsWithoutPublishingThem() = movingRun(false)
    @Test fun emptyDashboardStillQualifiesAllPackets() = movingRun(true)

    @Test fun calibratedPlanRetainsSlotsOnMissesAndSlowResponses() = movingRun(false,true)

    @Test fun fixedRotationBeforeCalibration() = movingRun(false,fixedOnly=true)
    @Test fun initialFiveRunEvenOnEmptyDashboard() = movingRun(true,fixedOnly=true)
    @Test fun unsupportedStandardOilDoesNotStarveCalibratedGmOil() = movingRun(false,oilFallback=true)
    @Test fun weightedProductionUsesThreeLogicalRequestsPerSweepAndRetainsFuelBlend() = movingRun(false,weightedOnly=true)
    @Test fun optimizedAutoRouteRetainsFixedSlotAfterFailure() = movingRun(false,optimizedOnly=true)
    private fun movingRun(empty: Boolean, reject:Boolean=false,fixedOnly:Boolean=false,oilFallback:Boolean=false,weightedOnly:Boolean=false,optimizedOnly:Boolean=false) {
        val signals=UniversalPidCatalog.parse(asset(UniversalPidCatalog.ASSET))
        val plan=DashboardAssociations(signals,if (empty) emptySet() else setOf("engine.crank_horsepower","engine.coolant",
            "fuel.level","engine.timing","engine.pedal_d","engine.throttle","transmission.gear",
            "transmission.temperature","engine.oil_temp","engine.oil_pressure","engine.maf"),
            trackTrip=true)
        val requested=mutableListOf<String>()
        val rejectOnce=mutableSetOf("010C0D","01628E04","01052F","22199A1940")
        val standard=setOf("010C0D628E04","010C0D628E0449","010C0D628E0410","010C0D628E0411",
            "0149110E101F","0149110E101F05","0149110E052F","010C0D628E040E","014911101F052F","01110E101F052F","010C0D","01628E04","0149110E","01101F","01052F")
        val raw=mapOf("0C" to "1000","0D" to "23","04" to "50","10" to "03E8","1F" to "0340",
            "62" to "A5","8E" to "87","63" to "0210","49" to "43","11" to "27","0E" to "88",
            "0F" to "55","05" to "70","2F" to "90","5C" to "88")
        var now=10000L
        var optimizedAttempts=0
        val link=object : com.aatorque.stats.obd.ObdTransport by OfflineElm() {
            override fun exchange(command:String,timeoutMs:Long):String {
                ReadOnlyGuard.checkCommand(command)
                requested.add(command)
                now+=if(command.startsWith("AT")) 10L else 48L
                if (command.startsWith("010C0D628E04") && command.length==14) now+=12L
                if (command=="0149110E052F") now-=4L
                if (oilFallback && command=="015C") { now+=170L; return "NO DATA" }
                if (reject && rejectOnce.remove(command)) return "NO DATA"
                if (reject && command=="010C0D") now+=120L
                return when(command) {
                    "ATDPN" -> "7"
                    "0100" -> "4100BE3FA813"
                    "221C1B199A" -> "18DAF111037F2231"
                    "221C1B" -> "18DAF11104621C1B64"
                    "221154" -> "18DAF111046211548C"
                    "221940" -> "18DAF1180462194079"
                    "22199A" -> "18DAF1180462199A06"
                    "22005E" -> "18DAF1110562005E0020"
                    "22009D" -> "18DAF1110762009D00E300E3"
                    "221C1B1154" -> "18DAF11107621C1B6411548C"
                    "22199A1940" -> "18DAF1180762199A06194079"
                    "22005E009D" -> first+"\r"+last
                    "221C1B1154005E" -> if(optimizedOnly) {
                        if(++optimizedAttempts==1) (first+"\r"+last).replace("142AF111","18DAF111") else "NO DATA"
                    } else if(weightedOnly) first+"\r"+last else "142AF111037F2231"
                    else -> {
                        if (command.startsWith("AT")) return "OK"
                        if (!command.startsWith("01")) return "NO DATA"
                        val body="41"+command.drop(2).chunked(2).filter { it.length==2 }
                            .joinToString("") { it+raw.getValue(it) }
                        if (body.length<=14) "18DAF1110"+(body.length/2)+body else
                            "18DAF1111"+(body.length/2).toString(16).uppercase().padStart(3,'0')+body.take(12)+
                                body.drop(12).chunked(14).mapIndexed { i,part ->
                                    "\r18DAF1112"+(i+1)+part.padEnd(14,'A')
                                }.joinToString("")
                    }
                }
            }
        }
        val reader=NativeObd(link,true,{now},pause={},drive=true,plan={plan},preferred=7,
            gm=GmAcquisition(catalog,true,true)) { _,_,_ -> }
        reader.initialize()
        reader.awaitEngine { _,_,_ -> }
        reader.ignitionAllowed={false}
        reader.rules=AcquisitionRules(asset("pids/acquisition.psv"))
        val logs=mutableListOf<String>()
        reader.performanceLog={ logs.add(it) }
        var saved:String?=null
        reader.saveBundleProfile={ _,data -> saved=data }
        if(reject) {
            val all=ProbeTarget.benchmarkPlan(emptyList(),plan.calculations,GmAcquisition(catalog,true,true),7)
            val profile=BundleProfile(all.filter { it.standard.size<5 }.associate { it.command to BundleProfile.Cost(5,5,48,60,0,"-","") } +
                ("221C1B1154005E" to BundleProfile.Cost(0,3,0,0,0,"-","Unsupported")),"Saved test")
            reader.loadBundleProfile={ profile.encode() }
        }
        if(oilFallback) {
            val all=ProbeTarget.benchmarkPlan(ProbeTarget.plan(plan,requireNotNull(reader.rules),
                GmAcquisition(catalog,true,false),true),plan.calculations,GmAcquisition(catalog,true,false),7)
            val cost=BundleProfile.Cost(5,5,48,60,0,"-","")
            val profile=BundleProfile(all.filter { it.skipped==null && it.standard.size<5 }.associate { it.command to cost } +
                mapOf("221C1B1154" to cost.copy(median=80,p95=90),
                    "015C" to cost.copy(ok=0,median=0,p95=0)), "Oil fallback")
            reader.loadBundleProfile={ profile.encode() }
        }
        if(weightedOnly || optimizedOnly) {
            val all=ProbeTarget.benchmarkPlan(ProbeTarget.plan(plan,requireNotNull(reader.rules),
                GmAcquisition(catalog,true,true),true),plan.calculations,GmAcquisition(catalog,true,true),7)
            val good=BundleProfile.Cost(12,12,48,65,0,"-","")
            val costs=all.filter { it.skipped==null && '-' !in it.command }.associate { it.command to good }
            val profile=if(optimizedOnly) BundleProfile(costs+(fuel.copy(mode=GmPacketProbe.Route.AUTO).key to good),
                "3.5 packs/s · weighted four-bundle qualified route=221C1B1154005E-AUTO")
                else BundleProfile(costs,"3.5 packs/s · weighted four-bundle qualified")
            reader.loadBundleProfile={ profile.encode() }
        }
        reader.read()
        assertFalse(requested.any { it in packets || it in standard })
        if (optimizedOnly) {
            requested.clear()
            repeat(3) { round ->
                val before=requested.size
                val frame=reader.read()
                val sent=requested.drop(before)
                assertNotNull(frame.hp); assertNotNull(frame.fuelRate)
                assertFalse(sent.any { it.startsWith("ATCP14") || it.startsWith("ATFCSM1") })
                if(round==0) assertTrue("221C1B1154005E" in sent)
                if(round==2) {
                    assertEquals(2,optimizedAttempts)
                    assertTrue("221C1B1154005E" in sent)
                    assertFalse("221C1B1154" in sent)
                    assertFalse("22005E" in sent)
                }
            }
            repeat(8) { assertNotNull(reader.read().hp) }
            assertEquals(6,optimizedAttempts)
            assertTrue(BundleStatus.current.rows.any { it.command=="221C1B1154005E-AUTO" && it.status.startsWith("Missed") })
            return
        }
        if (weightedOnly) {
            requested.clear()
            var lastFuelAt:Long?=null
            repeat(12) { round ->
                val before=requested.size
                val frame=reader.read()
                val sent=requested.drop(before).filterNot { it.startsWith("AT") }
                val gm=if(round%2==0) "221C1B1154005E" else "22199A1940"
                assertEquals(listOf("010C0D628E040E","014911101F052F",gm),sent)
                assertNotNull(frame.hp)
                assertNotNull(frame.extra["010E"])
                assertNotNull(frame.extra["0149"])
                assertNotNull(frame.extra["0111"])
                assertEquals(NativeFuelRate.Source.BLEND,frame.fuelRate?.source)
                val at=frame.ecuFuelRate!!.at
                if(round%2==1) assertEquals(lastFuelAt,at)
                else if(lastFuelAt!=null) assertTrue(at>lastFuelAt!!)
                lastFuelAt=at
                if(round>=1) {
                    assertNotNull(frame.enhanced["engine.oil_pressure"])
                    assertNotNull(frame.enhanced["engine.oil_temp"])
                    assertNotNull(frame.enhanced["transmission.gear"])
                    assertNotNull(frame.enhanced["transmission.temperature"])
                }
            }
            assertEquals(6,requested.count { it=="221C1B1154005E" })
            assertEquals(6,requested.count { it=="22199A1940" })
            assertFalse(requested.any { it in setOf("015C","010F","010B","0133","22009D","22199A","22005E") })
            return
        }
        if (oilFallback) {
            requested.clear()
            var oilReads=0
            repeat(30) {
                val frame=reader.read()
                if (frame.enhanced["engine.oil_temp"]!=null) oilReads++
                assertNotNull(frame.hp)
            }
            assertTrue("GM temperature delivered",oilReads>0)
            assertFalse("Standard oil retired","015C" in requested)
            assertTrue(requested.count { it=="221154" }>1)
            assertTrue(BundleStatus.current.rows.any { it.command=="221154" && it.slot.startsWith("Rot.") })
            return
        }
        if (fixedOnly) {
            requested.clear()
            val all=ProbeTarget.benchmarkPlan(ProbeTarget.plan(plan,requireNotNull(reader.rules),
                GmAcquisition(catalog,true,true),true),plan.calculations,GmAcquisition(catalog,true,true),7)
            val demand=all.filter { it.names.size==1 && BundleProfile.baseline.samples[it.command]?.good==true }
            val initial=requireNotNull(BundleProfile.baseline.choose(all,demand,emptySet()))
            assertEquals(listOf("010C0D628E0449","221C1B1154","22199A1940"),initial.first.map { it.command })
            val expected=initial.first.map { it.command }
            repeat(20) { round ->
                val before=requested.size
                val frame=reader.read()
                assertFalse(reader.testing)
                assertEquals(35.0,frame.kph!!,0.001)
                assertNotNull(frame.load)
                if (!empty) assertNotNull(frame.hp)
                assertNotNull(frame.fuelRate)
                val sent=requested.drop(before).filterNot { it.startsWith("AT") }
                    .map { if(it.startsWith("01") && it.length%2==1) it.dropLast(1) else it }
                assertEquals(expected+initial.second[round%initial.second.size].command,sent)
                if (!empty) assertNotNull(frame.enhanced["engine.oil_pressure"])
                assertFalse("Unqualified combined route must never be sent", "221C1B1154005E" in sent)
            }
            val view=BundleStatus.current
            assertEquals("Measured fallback",view.title)
            assertTrue(view.rows.any { it.command=="221C1B1154" })
            assertTrue(view.rows.any { it.command=="22005E" })
            assertFalse(view.rows.any { it.command.startsWith("221C1B1154005E") })
            return
        }
        if (reject) {
            requested.clear()
            var sequence=emptyList<String>()
            repeat(25) { round ->
                val start=requested.size
                val frame=reader.read()
                val sent=requested.drop(start).filterNot { it.startsWith("AT") }
                val view=BundleStatus.current
                val order=view.rows.filter { it.slot.startsWith("Rot.") }.map { it.command }
                if (round==0) sequence=order
                assertEquals(sequence,order)
                assertEquals(listOf("010C0D","01628E04","221C1B1154","22199A1940",sequence[round%sequence.size]),sent.take(5))
                assertFalse(sent.any { it in setOf("010C","010D","0162","018E","0104","01628E","0105","012F","22199A","221940") })
                if(round==0) {
                    assertNull(frame.kph)
                    assertNull(frame.hp)
                    assertNull(frame.load)
                } else {
                    assertNotNull(frame.hp)
                    assertNotNull(frame.load)
                    assertEquals(35.0,frame.kph!!,0.001)
                }
            }
            assertTrue(rejectOnce.toString(),rejectOnce.isEmpty())
            assertEquals(25,requested.count { it=="010C0D" })
            assertEquals(25,requested.count { it=="01628E04" })
            for (cmd in listOf("010C0D","01628E04","01052F","22199A1940")) {
                assertTrue(cmd,requested.count { it==cmd }>1)
                assertTrue(cmd,BundleStatus.current.rows.any { it.command==cmd && it.status=="Missed ×1" })
            }
            assertFalse(requested.any { it.startsWith("22207E") || it.startsWith("2220D0") })
            return
        }
        PidPerformance.start()
        try {
            var rounds=0
            var mixedSweeps=0
            while(PidPerformance.screen.active && rounds++<600) {
                val mixed=PidPerformance.run?.mixed
                val start=requested.size
                val frame=reader.read()
                if(mixed!=null) {
                    mixedSweeps++
                    val sent=requested.drop(start).filterNot { it.startsWith("AT") }
                        .map { if(it.startsWith("01") && it.length%2==1) it.dropLast(1) else it }
                    assertEquals(mixed.core.map { it.command },sent.take(mixed.core.size))
                    assertFalse("No duplicate motion probes in mixed sweeps: $sent",sent.any { it=="010C" || it=="010D" })
                    assertTrue("A scheduled fuel read must not be duplicated",sent.count { it=="22005E" }<=1)
                }
                assertTrue(reader.testing)
                assertTrue(frame.enhanced.isEmpty())
                assertNull(frame.hp)
                assertEquals(1.6,frame.ecuFuelRate!!.litersPerHour,0.001)
            }
            assertTrue(mixedSweeps>0)
            val screen=PidPerformance.screen
            assertTrue(screen.message,screen.message.startsWith("Complete"))
            assertTrue(screen.capacity.orEmpty().contains("packs/s"))
            val report=logs.single { it.startsWith("mixed durationMs=") }
            assertTrue(report,report.substringAfter("durationMs=").substringBefore(" ").toLong()>=30000L)
            val measuredCore="core=[010C0D628E0449, 221C1B1154, 22199A1940]"
            assertTrue(report,measuredCore in report)
            assertTrue(report,"22005E009D" !in report && "221C1B1154005E" !in report && "22005E" in report)
            assertTrue(report,"failures={}" in report)
            assertTrue(report,"supportReads=" in report && "workerGapMs=" in report)
            for (cmd in standard+packets.keys) {
                val rows=screen.results.filter { it.command==cmd }
                assertTrue(cmd,rows.size>=2)
                if (cmd=="221C1B1154005E" || cmd=="221C1B199A") assertTrue(rows.all { it.ok==0 && it.comparison=="Unsupported" })
                else assertTrue(cmd,rows.all { it.ok>0 && it.ok==it.attempts })
            }
            assertTrue(logs.any { "NRC 31" in it && "batch=221C1B1154005E" in it })
            for (cmd in standard+packets.keys) {
                val members=packets[cmd]?.fields?.map { it.request }
                    ?: cmd.drop(2).chunked(2).map { "01"+it }
                for (id in members) assertTrue("$id before $cmd",
                    screen.results.indexOfFirst { it.command==id && it.ok>0 } in
                        0 until screen.results.indexOfFirst { it.command==cmd })
            }
            val measured=requireNotNull(BundleProfile.decode(saved))
            assertEquals("Unsupported",measured.samples.getValue("221C1B1154005E").reason)
            assertNotNull(measured.frozen)
            assertEquals(requireNotNull(measured.frozen).commands,screen.schedule.map { it.command })
            assertTrue(screen.schedule.all { it.hz>0 && it.averageMs!=null && it.p95!=null })
            requested.clear()
            repeat(12) {
                val frame=reader.read()
                assertFalse(reader.testing)
                assertNotNull(frame.load)
                assertNotNull(frame.fuelRate)
                if(!empty) assertNotNull(frame.hp)
            }
            val view=BundleStatus.current
            assertEquals("Calibrated rotation",view.title)
            assertEquals(12,requested.count { it=="221C1B1154" })
            assertEquals("010C0D628E0449",view.rows.first().command)
            assertEquals(12,requested.count { it=="22199A1940" })
            assertTrue(logs.any { "batch=010C0D628E04 " in it && "savedVsSplitMs=48" in it })
            assertFalse("221C1B199A" in requested)
            assertTrue(view.rows.any { it.command=="221C1B1154005E" && it.slot=="Out" })
            assertFalse("221C1B1154005E" in requested)
            assertFalse("22005E009D" in requested) // 148 ms routed vs two 48 ms reads
            assertTrue("22005E" in requested)
            assertTrue("22199A1940" in requested)
            assertFalse("22009D" in requested)
            assertFalse(view.rows.any { it.command.contains("0F") && it.command.startsWith("01") })
            assertTrue("01101F" in requested || "01110E101F052F" in requested)
            PidPerformance.start()
            reader.read()
            PidPerformance.stop("Stopped")
            reader.read()
            assertEquals(measured,BundleProfile.decode(saved))
            assertEquals("Calibrated rotation",BundleStatus.current.title)
        } finally { PidPerformance.stop("cleanup") }
    }

    @Test fun compareOncePerRequestAndKeepIndividualChangeMetrics() {
        val singles=fuel.fields.map { ProbeTarget(it.request,listOf(it.signal),enhanced=it.signal) }
        val plan=singles+ProbeTarget(fuel.command,singles.map { it.label },gmPacket=fuel)
        val log=mutableListOf<String>()
        PidPerformance.start()
        try {
            val run=PidPerformance.run!!
            for (target in plan) repeat(3) {
                assertEquals(target,run.next(plan,true,1000L))
                val rows=(0..2).map { i ->
                    if (target.gmPacket==null) PidPerformance.Reading(1000L+i*60,60L,listOf(1.0))
                    else PidPerformance.Reading(1000L+i*90,90L,listOf(1.0,i.toDouble(),i*2.0),
                        GmPacketProbe.Reply(listOf(1.0,i.toDouble(),i*2.0),"OK",42L,2))
                }
                run.finish(rows,true) { line -> log.add(line) }
            }
            val triple=PidPerformance.screen.results.takeLast(3)
            assertEquals(listOf(0,6,6),triple.map { it.changes })
            assertTrue(triple.all { it.comparison=="Save 90 ms" })
            assertEquals(1,log.count { "wireMedianMs=42" in it && "singlesSumMs=180" in it })
        } finally { PidPerformance.stop("cleanup") }
    }

    @Test fun mixedCountsOnlyCompletePacksIncludesWorkerTimeAndResetsOnStops() {
        fun target(cmd:String)=ProbeTarget(cmd,listOf(cmd))
        val targets=listOf("010C0D","01628E04","01101F","0149110E").map { target(it) }
        val results=targets.map { PidPerformance.Result(it.command,it.label,3,3,40,50,45,0,null,null) }
        val mixed=requireNotNull(PidPerformance.Mixed.qualified(targets,results))
        val a=PidPerformance.Reading(100,40,listOf(1.0,2.0))
        val b=PidPerformance.Reading(140,40,listOf(3.0,4.0,5.0))
        val error=PidPerformance.Reading(190,50,null)
        assertEquals("01101F",mixed.at(5).command)
        mixed.record(0,200,listOf(a))
        mixed.pause()
        assertEquals("010C0D",mixed.current.command)
        mixed.record(5000,5500,listOf(a,error,b))
        mixed.record(5600,5800,listOf(a,b,error))
        assertEquals(1000L,mixed.elapsed)
        assertEquals("1.00 packs/s · 5.00 reads/s · 12.00 values/s · 2 failed",mixed.summary)
        assertTrue("packs=1/2" in mixed.report())
        assertTrue("supportAndGapMs=700" in mixed.report())
        assertEquals("Test requests 30.0% · Support 0.0% · Other time 70.0%",mixed.duty)
    }

    @Test fun mixedFallsBackToSinglesAndDeclinesIncompleteCore() {
        val targets=listOf("010C","010D","01628E04","0162","018E","0104","0110").map { ProbeTarget(it,listOf(it)) }
        val results=targets.map { PidPerformance.Result(it.command,it.label,
            if (it.command=="01628E04") 2 else 3,3,40,50,45,0,null,null) }
        val mixed=requireNotNull(PidPerformance.Mixed.qualified(targets,results))
        assertEquals(listOf("010C","010D","0162","018E","0104"),mixed.core.map { it.command })
        assertNull(PidPerformance.Mixed.qualified(targets,results.drop(1)))
    }

    @Test fun calibrationReplansForDemandAndIgnoresUnverifiedOrSlowerBundles() {
        val graph=CalculationPlan(UniversalPidCatalog.parse(asset(UniversalPidCatalog.ASSET)),emptyList())
        val all=ProbeTarget.benchmarkPlan(emptyList(),graph,GmAcquisition(catalog,true,true),7)
        val good=BundleProfile.Cost(4,4,40,65,0,"-","")
        val profile=BundleProfile(all.filter { it.standard.size<5 }.associate { it.command to good } + mapOf(
            "010C0D" to good.copy(median=120,p95=150),
            "22199A1940" to good.copy(ok=3),
            "0149110E" to good.copy(mixedFailures=1), "01491104" to good.copy(ok=0),
            "221C1B1154005E" to good.copy(ok=0)), "3.5 packs/s")
        fun select(vararg ids:String)=requireNotNull(profile.choose(all,
            all.filter { it.command in ids },emptySet()))
        val small=select("011F","0110","0105","012F")
        assertEquals(listOf("010C","010D","01628E04"),small.first.map { it.command })
        assertEquals(listOf("01101F","01052F"),small.second.map { it.command })
        val expanded=select("0105","012F","0149","0111","010E","22199A","221940")
        assertEquals(listOf("010C","010D","01628E04","22199A"),expanded.first.map { it.command })
        assertEquals(listOf("0149","0111","010E","01052F","221940"),expanded.second.map { it.command })
        assertEquals(profile,BundleProfile.decode(profile.encode()))
        assertNull(BundleProfile.decode("bad data"))
        assertNull(BundleProfile.decode(profile.encode().dropLast(3)))
    }

    @Test fun initialRejectionOnlySplitsTheAffectedGroups() {
        val graph=CalculationPlan(UniversalPidCatalog.parse(asset(UniversalPidCatalog.ASSET)),emptyList())
        val all=ProbeTarget.benchmarkPlan(emptyList(),graph,GmAcquisition(catalog,true,true),7)
        val fallback=requireNotNull(PidPerformance.Mixed.initial(all,emptyList(),setOf("01628E04")))
        assertEquals(listOf("010C0D","01628E","0104","221C1B1154","22199A1940"),fallback.core.map { it.command })
        assertEquals(listOf("0149110E","01101F","01052F",
            "22005E"),fallback.background.map { it.command })
    }

    @Test fun packedCoreRequiresDemandAndCompetitiveTimings() {
        val graph=CalculationPlan(UniversalPidCatalog.parse(asset(UniversalPidCatalog.ASSET)),emptyList())
        val all=ProbeTarget.benchmarkPlan(emptyList(),graph,GmAcquisition(catalog,true,true),7)
        val good=BundleProfile.Cost(5,5,40,60,0,"-","")
        fun select(ab:Long,six:Long):List<String> {
            val profile=BundleProfile(all.associate { it.command to good } + mapOf(
                "010C0D628E04" to good.copy(median=ab,p95=ab+20),
                "010C0D628E0449" to good.copy(median=six,p95=six+20)), "Test")
            val demand=all.filter { it.command in setOf("0149","011F") }
            val plan=requireNotNull(profile.choose(all,demand,emptySet()))
            if(six<=ab && six<=80) assertFalse(plan.second.any { "0149" in it.memberIds })
            return plan.first.map { it.command }
        }
        assertEquals(listOf("010C0D628E0449"),select(55,55))
        assertEquals(listOf("010C0D628E04"),select(55,65))
        assertEquals(listOf("010C0D","01628E04"),select(90,95))
    }

    @Test fun standardMultiFrameRejectsBrokenSequenceAndMixedResponders() {
        val first="18DAF111100C410C10000D23"
        val last="18DAF1112162A58E870450AA"
        fun parse(raw:String)=CanEnvelope.decode(raw,"18DAF111",12,false,"01") { body,count ->
            assertEquals("410C10000D2362A58E870450",body)
            GmPacketProbe.Reply(emptyList(),"OK",frames=count)
        }
        assertEquals(2,parse(first+" "+last).frames)
        for (bad in listOf(first,last,first+" "+last.replace("F111","F118"), first+" "+last.replace("2162","2262"),
            first+" "+last.dropLast(4),first+" "+last+" "+last)) assertNull(parse(bad).values)
    }

    @Test fun pressureKeepsCoreSlotWhenPairIsUnavailableOrSlower() {
        val graph=CalculationPlan(UniversalPidCatalog.parse(asset(UniversalPidCatalog.ASSET)),emptyList())
        val all=ProbeTarget.benchmarkPlan(emptyList(),graph,GmAcquisition(catalog,true,true),7)
        val demand=all.filter { it.command in setOf("221C1B","221154","011F") }
        val initial=requireNotNull(PidPerformance.Mixed.initial(all,demand,setOf("221C1B1154")))
        assertTrue(initial.core.any { it.command=="221C1B" })
        assertTrue(initial.background.any { it.command=="221154" })
        val good=BundleProfile.Cost(5,5,40,60,0,"-","")
        val profile=BundleProfile(all.filter { it.standard.size<5 }.associate { it.command to good } + mapOf(
            "221C1B1154" to good.copy(median=55),
            "221C1B1154005E" to good.copy(median=100,p95=130)
        ),"Test")
        val selected=requireNotNull(PidPerformance.Mixed.calibrated(profile,all,demand,emptySet()))
        assertEquals("221C1B",selected.core.last().command)
        assertTrue(selected.background.any { it.command=="221154" })
        assertFalse(selected.background.any { it.readsOilPressure })
    }

    @Test fun morningMeasuredProfilePrefersPedalAndOilPairWithoutCrossModulePacking() {
        val graph=CalculationPlan(UniversalPidCatalog.parse(asset(UniversalPidCatalog.ASSET)),emptyList())
        val all=ProbeTarget.benchmarkPlan(emptyList(),graph,GmAcquisition(catalog,true,false),7)
        fun cost(n:Int,median:Long,tail:Long)=BundleProfile.Cost(n,n,median,tail,0,"-","")
        val costs=mapOf(
            "010C" to cost(39,42,47),"010D" to cost(24,57,68),
            "0162" to cost(35,42,86),"018E" to cost(37,42,62),"0104" to cost(24,52,86),
            "010C0D" to cost(36,42,52),"01628E04" to cost(35,43,64),
            "010C0D628E04" to cost(18,76,104),"010C0D628E0449" to cost(18,80,155),
            "0149" to cost(25,58,68),"0111" to cost(24,50,77),"010E" to cost(24,50,133),
            "0110" to cost(24,57,98),"011F" to cost(37,41,120),"01101F" to cost(61,20,41),
            "0105" to cost(26,48,77),"012F" to cost(25,51,74),"010F" to cost(26,50,143),
            "0149110E052F" to cost(18,77,152),
            "221C1B" to cost(25,57,62),"221154" to cost(23,52,124),
            "221C1B1154" to cost(22,59,86),
            "22199A" to cost(24,58,74),"221940" to cost(24,57,78),
            "22199A1940" to cost(18,77,79),"22005E" to cost(24,49,86),"22009D" to cost(24,49,94)
        )
        val demand=all.filter { it.names.size==1 && it.command in costs }
        val plan=requireNotNull(BundleProfile(costs,"Dec 31 test").choose(all,demand,emptySet()))
        assertEquals(listOf("010C0D628E0449","221C1B1154","22199A1940"),plan.first.map { it.command })
        assertEquals(setOf("0149110E052F","01101F","22005E"),plan.second.map { it.command }.toSet())
        assertFalse((plan.first+plan.second).any { it.command in setOf("221C1B199A","22005E009D","221C1B1154005E","015C") })
    }
    @Test fun afternoonMeasuredCostsPreferSplitGmAndQualifyFiveBundlesOnlyWhenFaster() {
        val graph=CalculationPlan(UniversalPidCatalog.parse(asset(UniversalPidCatalog.ASSET)),emptyList())
        val all=ProbeTarget.benchmarkPlan(emptyList(),graph,GmAcquisition(catalog,true,true),7)
        fun cost(n:Int,median:Long,tail:Long)=BundleProfile.Cost(n,n,median,tail,0,"-","")
        // Dec 31 12:30-12:32 moving test: combined three-DID GM request
        // authenticated every field, but its total transaction cost was 180 ms.
        val costs=mapOf(
            "010C" to cost(36,43,67),"010D" to cost(24,58,77),
            "0162" to cost(30,42,135),"018E" to cost(33,43,67),"0104" to cost(18,72,209),
            "010C0D" to cost(21,61,116),"01628E04" to cost(24,58,87),
            "010C0D628E04" to cost(18,77,146),"010C0D628E0449" to cost(16,81,153),
            "010C0D628E040E" to cost(19,77,102),"010C0D628E0411" to cost(18,80,99),
            "010C0D628E0410" to cost(15,96,189),
            "0149" to cost(26,56,76),"0111" to cost(45,24,48),"010E" to cost(25,52,88),
            "0110" to cost(33,42,87),"011F" to cost(36,43,67),"01101F" to cost(30,43,95),
            "0105" to cost(23,57,81),"012F" to cost(21,60,137),"01052F" to cost(33,43,82),
            "0149110E" to cost(34,43,65),"0149110E101F" to cost(18,73,183),
            "0149110E101F05" to cost(16,79,206),"0149110E052F" to cost(16,77,163),
            "014911101F052F" to cost(17,78,169),
            "221C1B" to cost(23,50,99),"221154" to cost(27,56,74),"22005E" to cost(24,58,68),
            "221C1B1154" to cost(21,54,86),"221C1B1154005E" to cost(9,180,203),
            "22199A" to cost(24,50,81),"221940" to cost(26,51,78),"22199A1940" to cost(20,76,118)
        )
        val demand=all.filter { it.names.size==1 && it.command in costs }
        // A successful standalone response is not evidence that a routed bundle is faster.
        val original=requireNotNull(BundleProfile(costs,"").choose(all,demand,emptySet()))
        assertEquals(listOf("010C0D628E0449","221C1B1154","22199A1940"),original.first.map { it.command })
        assertTrue(original.second.any { it.command=="22005E" })
        assertFalse((original.first+original.second).any { it.command=="221C1B1154005E" })
        assertFalse((original.first+original.second).any { it.command=="01110E101F052F" })
        // Five-bundle packing is eligible only after all six management PIDs
        // return a validated response at competitive measured total cost.
        val management="01110E101F052F"
        val five=requireNotNull(BundleProfile(costs+(management to cost(18,80,150)),"")
            .choose(all,demand,emptySet()))
        assertEquals(listOf("010C0D628E0449","221C1B1154","22199A1940"),five.first.map { it.command })
        assertEquals(setOf(management,"22005E"),five.second.map { it.command }.toSet())
        val failed=requireNotNull(BundleProfile(costs+(management to cost(18,80,150).copy(ok=17)),"")
            .choose(all,demand,emptySet()))
        assertFalse((failed.first+failed.second).any { it.command==management })
        val slower=requireNotNull(BundleProfile(costs+(management to cost(18,200,220)),"")
            .choose(all,demand,emptySet()))
        assertFalse((slower.first+slower.second).any { it.command==management })
        // A stale saved four-bundle marker cannot override slower current costs.
        val saved=requireNotNull(BundleProfile(costs,"weighted four-bundle qualified").choose(all,demand,emptySet()))
        assertFalse((saved.first+saved.second).any { it.command=="221C1B1154005E" })
    }

    @Test fun fourBundleTargetRequiresFullMixedQualificationAndSafeRoute() {
        val graph=CalculationPlan(UniversalPidCatalog.parse(asset(UniversalPidCatalog.ASSET)),emptyList())
        val all=ProbeTarget.benchmarkPlan(emptyList(),graph,GmAcquisition(catalog,true,true),7)
        val exact=setOf("010C0D628E040E","221C1B1154005E","22199A1940","014911101F052F")
        val good=BundleProfile.Cost(12,12,40,65,0,"-","")
        val profile=BundleProfile(all.filter { it.skipped==null && '-' !in it.command }.associate { it.command to good },"")
        val selected=requireNotNull(PidPerformance.Mixed.calibrated(profile,all,all,emptySet()))
        assertTrue(selected.fourBundle)
        assertEquals(exact,(selected.core+selected.background).map { it.command }.toSet())
        assertEquals(listOf("010C0D628E040E","014911101F052F"),selected.core.map { it.command })
        assertEquals(listOf("221C1B1154005E","22199A1940"),selected.background.map { it.command })
        val results=all.filter { it.command in exact }.map {
            PidPerformance.Result(it.command,it.label,12,12,40,65,45,0,null,null)
        }
        // A clean mixed sweep qualifies independently of downstream APL limits.
        repeat(100) { i ->
            val start=i*300L
            selected.record(start,start+300L,List(3) { j ->
                PidPerformance.Reading(start+(j+1)*100L,100L,listOf(1.0))
            })
        }
        val persisted=requireNotNull(selected.calibration(results))
        assertTrue(persisted.capacity.contains("weighted four-bundle qualified"))
        assertTrue(requireNotNull(PidPerformance.Mixed.calibrated(persisted,all,all,emptySet())).fourBundle)
        val prior=profile.copy(capacity="old isolated measurements")
        assertFalse(requireNotNull(PidPerformance.Mixed.calibrated(prior,all,all,emptySet())).fourBundle)
        val routeOff=ProbeTarget.benchmarkPlan(emptyList(),graph,GmAcquisition(catalog,true,false),7)
        val off=PidPerformance.Mixed.calibrated(profile,routeOff,routeOff,emptySet())
        assertFalse(off?.fourBundle==true)
        val slow=requireNotNull(PidPerformance.Mixed.calibrated(profile,all,all,emptySet()))
        repeat(60) { i ->
            val start=i*500L
            slow.record(start,start+500L,List(3) { j ->
                PidPerformance.Reading(start+(j+1)*166L,166L,listOf(1.0))
            })
        }
        val slowProfile=requireNotNull(slow.calibration(results))
        // A slow clean workload is still measurable; the final comparison
        // retains the faster profile without a downstream cadence veto.
        assertFalse(slowProfile.noSlowerThan(persisted))
        assertFalse(slow.shouldTestSplit())
        assertFalse(selected.shouldTestSplit())

        // Reproduce the Dec 31 rejection: about 4.24 cycles/s except for one
        // 421 ms management gap. Full replies and higher measured throughput
        // must qualify, including the automatic route, without supplementals.
        val triple="221C1B1154005E-AUTO"
        val autoProfile=profile.copy(samples=profile.samples+(triple to good))
        val auto=requireNotNull(PidPerformance.Mixed.calibrated(autoProfile,all,all,emptySet()))
        assertTrue(auto.fourBundle)
        // Auto wins a tie against a routed ECM request.
        assertTrue(auto.background.any { it.command==triple })
        val autoResults=(auto.core+auto.background).map {
            PidPerformance.Result(it.command,it.label,12,12,40,65,45,0,null,null)
        }
        var start=0L
        repeat(128) { i ->
            val span=if(i==50) 421L else 235L
            val targets=(0..auto.core.size).map { auto.at(it) }
            auto.record(start,start+span,targets.mapIndexed { j,t ->
                val offsets=listOf(60L,140L,span)
                PidPerformance.Reading(start+offsets[j],offsets[j]-(offsets.getOrNull(j-1) ?: 0L),
                    List(t.coveredIds.size) { 1.0 })
            })
            start+=span
        }
        val fast=requireNotNull(auto.calibration(autoResults))
        assertTrue(fast.noSlowerThan(BundleProfile.baseline))
        assertTrue(requireNotNull(fast.reportedHz)>4.0)
        assertTrue(requireNotNull(fast.reportedValuesHz)>60.0)
        assertTrue(auto.report().contains("supportReads=0"))
        assertTrue(auto.report().contains("managementMaxGapMs=421"))
        assertFalse(auto.shouldTestSplit())
        val failed=requireNotNull(PidPerformance.Mixed.calibrated(autoProfile,all,all,emptySet()))
        repeat(100) { i ->
            val t=i*300L
            failed.record(t,t+300L,List(3) { j ->
                PidPerformance.Reading(t+(j+1)*100L,100L,if(i==50 && j==2) null else listOf(1.0))
            })
        }
        assertNull(failed.calibration(autoResults))
        assertTrue(failed.shouldTestSplit())
    }

}
