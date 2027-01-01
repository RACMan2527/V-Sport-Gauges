package com.aatorque.stats

import com.aatorque.stats.NativeObd.Pid
import com.aatorque.stats.obd.*
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class NativeObdTest {
    private val source by lazy {
        listOf("src/main/assets/","app/src/main/assets/")
            .map { java.io.File(it+UniversalPidCatalog.ASSET) }.first { it.isFile }.readText()
    }
    private val catalog by lazy { UniversalPidCatalog.parse(source) }
    private val diagnostic by lazy { DashboardAssociations(catalog,setOf("engine.crank_horsepower")) }

    @Test fun catalogOnlySignalUsesDeclaredWidthFormulaAndLimitsOncePerFrame() {
        val row = "vehicle.control_voltage|Control Module Voltage|V|STANDARD|42,0|0142|2|(256*A+B)/1000|0|20|NORMAL|"
        val expanded = UniversalPidCatalog.parse(source.trimEnd()+"\n"+row)
        val plan = DashboardAssociations(expanded,setOf("42,0","vehicle.control_voltage","0142,0"))
        val link = Script()
        var reply = "7E80441421388"
        link.overrideReply = { if (it == "0142") reply else null }
        val reader = NativeObd(link,false,{0L},drive=true,plan={plan}) { _,_,_ -> }
        val sample = reader.read()
        for (binding in plan.bindings.values) assertEquals(5.0,binding.read(sample)!!,0.0)
        assertEquals(1,link.calls.count { it == "0142" })
        for (bad in listOf("7E8044142FFFF","7E803414213","7E80441431388","7E90441421388","NO DATA")) {
            reply = bad
            val frame = reader.read()
            assertTrue(plan.bindings.values.all { it.read(frame) == null })
        }
    }

    @Test fun catalogChangesAffectExistingSensorsAndCalculatedInputs() {
        val edited = source.replace("0105|1|A-40","0105|1|A-30")
            .replace("0162|1|A-125","0162|1|A-120")
        val plan = DashboardAssociations(UniversalPidCatalog.parse(edited),
            setOf("05,0","engine.crank_horsepower"))
        val reader = NativeObd(Script(),false,{0L},drive=true,plan={plan}) { _,_,_ -> }
        val sample = reader.read()
        assertEquals(60.0,plan.bindings.getValue("05,0").read(sample)!!,0.0)
        assertEquals(0.35*528*0.737562,sample.torque!!,0.0001)
    }

    @Test fun schedulingPreservesTokensExpiresAndBacksOff() {
        val queue = NativeSchedule()
        val keys = listOf("a","b")
        assertEquals("a",queue.next(keys,0))
        queue.record("a",2.0,0,300)
        assertEquals("b",queue.next(keys,300))
        queue.record("b",4.0,300,1000)
        assertEquals("a",queue.next(keys,300))
        assertEquals(300L,queue.sample("b",900)!!.at)
        assertNull(queue.sample("b",2301))
        repeat(3) { queue.record("a",null,400L+it*300L,300) }
        assertEquals(0L,queue.sample("a",1000)!!.at)
        assertEquals(2.0,queue.sample("a",2000)!!.value,0.0)
        assertNull(queue.sample("a",2001))
        assertEquals("expired_after_request_failure",queue.unavailableReason("a",2001))
        assertFalse(queue.ready("a",1999))
        assertTrue(queue.ready("a",2000))
        queue.record("a",5.0,2000,300)
        assertTrue(queue.ready("a",2300))
        queue.retain(emptySet())
        assertNull(queue.sample("a",2300))
    }

    @Test fun temperatureDashboardSweepsSixDemandedSignalsBeforeExpiry() {
        val q = NativeSchedule()
        val keys = listOf("engine.oil_temp","transmission.temperature","transmission.gear","0105","010E","012F")
        repeat(100) { frame ->
            val now = frame * 600L
            val due = q.slowReads(keys,now)
            assertTrue(due.size <= 3)
            for (id in due) q.record(id,1.0,now,if (id == "010E") 300L else 1000L)
            if (frame > 0) for (id in keys) assertNotNull(q.sample(id,now))
        }
        assertEquals(0L,q.expired)
        assertTrue(q.slowReads(keys.take(2),70000L).size == 1)
        assertNull(q.sample("0105",70000L))
    }

    @Test fun liveScheduleSharesSlowSlotsWithoutSlowingCoreDemand() {
        var now = 0L
        val link = Script()
        val plan = DashboardAssociations(catalog,setOf("05,0","0f,0","49,0"))
        link.overrideReply = { cmd -> when (cmd) {
            "010F" -> "7E803410F50"
            "0149" -> "7E803414980"
            else -> null
        } }
        val reader = NativeObd(link,true,{now},drive=true,plan={plan}) { _,_,_ -> }
        val coolant = plan.bindings.getValue("05,0")
        val first = reader.read()
        assertEquals(50.0,coolant.read(first)!!,0.0)
        assertFalse("010F" in link.calls)
        now = 100
        val second = reader.read()
        assertEquals(coolant.sampledAt(first),coolant.sampledAt(second))
        assertNull(plan.bindings.getValue("0f,0").read(second))
        for (i in 2..10) { now = i*100L; reader.read() }
        for (cmd in listOf("010D","010C","0104","0149")) assertEquals(11,link.calls.count { it == cmd })
        assertEquals(3,link.calls.count { it == "011F" })
        assertEquals(2,link.calls.count { it == "0105" })
        assertEquals(0,link.calls.count { it == "010F" })
    }

    @Test fun changingDemandSharesInputsAndUsesCatalogMath() {
        val link = Script()
        var current = DashboardAssociations(catalog,setOf("0c,0"))
        val reader = NativeObd(link,false,{0L},drive=true,plan={current}) { _,_,_ -> }
        assertNull(reader.read().hp)
        assertEquals(listOf("010D","010C","011F","0104"),link.calls)
        link.calls.clear()
        current = DashboardAssociations(catalog,setOf("62,0"))
        assertEquals(40.0,current.bindings.getValue("62,0").read(reader.read())!!,0.0)
        assertFalse("0163" in link.calls || "018E" in link.calls)
        link.calls.clear()
        current = DashboardAssociations(catalog,setOf("engine.crank_horsepower","engine.crank_torque","0c,0","62,0"))
        repeat(2) { assertNotNull(reader.read().hp) }
        for (cmd in listOf("010C","0162","018E")) assertEquals(2,link.calls.count { it == cmd })
        assertEquals(1,link.calls.count { it == "0163" })
        current = DashboardAssociations(UniversalPidCatalog.parse(source.replace("/5252","/1000")),
            setOf("engine.crank_horsepower"))
        val frame = reader.read()
        assertEquals(frame.torque!!*frame.rpm!!/1000,frame.hp!!,0.00001)
        link.calls.clear()
        current = DashboardAssociations(catalog,emptySet())
        assertNull(reader.read().torque)
        assertEquals(listOf("010D","010C","011F","0104"),link.calls)
    }

    @Test fun calculationBoundaries() {
        val raw = mapOf(Pid.RPM to 301.0,Pid.ACTUAL to 5.0,Pid.FRICTION to 10.0,Pid.REFERENCE to 528.0)
        val plan = diagnostic.calculations
        assertTrue(plan.evaluate(raw,500).getValue("engine.crank_horsepower") < 0)
        assertTrue(plan.evaluate(raw,501).isEmpty())
        assertTrue(plan.evaluate(raw + (Pid.RPM to 300.0),0).isEmpty())
        assertTrue(plan.evaluate(raw - Pid.FRICTION,0).isEmpty())
        assertNull(PidFormula.compileNamed("a/0",listOf("a")).calculate(doubleArrayOf(1.0)))
        assertTrue(runCatching { UniversalPidCatalog.parse(source.replace("/5252","/5252)")) }.isFailure)
    }

    @Test fun standbyRequiresFreshOffAndNeverBlocksRunningRpm() {
        val off = SourceIgnition.PowerSample(0,100L)
        assertTrue(SourceIgnition.standby(off,101L,null,null))
        assertTrue(SourceIgnition.standby(off,101L,0.0,0.0))
        assertFalse(SourceIgnition.standby(null,101L,null,null))
        assertFalse(SourceIgnition.standby(off,10101L,null,null))
        assertFalse(SourceIgnition.standby(off.copy(byte=1),101L,null,null))
        assertFalse(SourceIgnition.standby(off,101L,null,1.0))
        val link = Script()
        var reports = 0
        val reader = NativeObd(link,false,{101L}) { _,_,_ -> reports++ }
        link.overrideReply = { "NO DATA" }
        assertNull(reader.wakeRpm())
        link.overrideReply = { "7E804410C0C80" }
        val rpm = reader.wakeRpm()
        assertEquals(800.0,rpm!!,0.0)
        assertFalse(SourceIgnition.standby(off,101L,rpm,null))
        assertEquals(listOf("010C","010C"),link.calls)
        assertEquals(0,reports)
        assertEquals(0,reader.invalidReplies+reader.missingReplies)
    }

    @Test fun failedSpeedReadIsCountedOncePerRoundByReplyType() {
        val link = Script()
        val failed = mutableListOf<String>()
        val reader = NativeObd(link,false,{0L}) { cmd,_,v -> if(v==null) failed.add(cmd) }
        var reply = "NO DATA"
        link.overrideReply = { if (it == "010D") reply else null }
        reader.read()
        assertEquals(1,failed.count { it=="010D" })
        assertEquals(failed.size,reader.invalidReplies+reader.missingReplies)
        assertTrue(reader.missingReplies >= 1)
        failed.clear()
        reply = "7E802410D"
        reader.read()
        assertEquals(1,failed.count { it=="010D" })
        assertEquals(failed.size,reader.invalidReplies+reader.missingReplies)
        assertTrue(reader.invalidReplies >= 1)
    }

    private class Script : ObdTransport by OfflineElm() {
        val calls = mutableListOf<String>()
        var overrideReply: (String) -> String? = { null }
        private val elm = OfflineElm()
        override fun exchange(command: String, timeoutMs: Long): String {
            calls += command
            return overrideReply(command) ?: elm.exchange(command,timeoutMs)
        }
    }

    @Test fun movingBenchmarkIsolatesRequestsRetainsFuelAndRestoresNormalPolling() {
        val link=Script()
        val elm=OfflineElm()
        var now=10000L
        var moving=false
        val plan=DashboardAssociations(catalog,setOf("engine.crank_horsepower"),trackTrip=true)
        link.overrideReply={ cmd ->
            now+=40L
            when {
                cmd=="ATDPN" -> "6"
                cmd.startsWith("AT") -> "OK"
                cmd=="010D" -> if(moving) "7E803410D20" else "7E803410D00"
                cmd=="01628E" || cmd=="01628E1" -> "7E8054162A58E87"
                cmd in setOf("0149","0111","010E","012F","010F","010C0D","01628E04",
                    "0149110E","01491104","01101F","01052F","01052F0F") -> "NO DATA"
                cmd.length==5 && cmd.endsWith("1") -> elm.exchange(cmd.dropLast(1),1000L)
                else -> null
            }
        }
        val reader=NativeObd(link,true,{now},pause={},drive=true,preferred=6,plan={plan}) { _,_,_ -> }
        reader.initialize()
        reader.awaitEngine { _,_,_ -> }
        reader.rules=AcquisitionRules(listOf("src/main/assets/","app/src/main/assets/")
            .map { java.io.File(it+"pids/acquisition.psv") }.first { it.isFile }.readText())
        reader.publish={ _,_-> }
        val entries=mutableListOf<String>()
        reader.performanceLog={ entries.add(it) }
        reader.read()
        PidPerformance.start()
        try {
            reader.read()
            assertFalse(reader.testing)
            assertTrue(PidPerformance.screen.results.isEmpty())
            moving=true
            var passes=0
            val began=now
            // One actual sweep per mixed frame; completion is a measured time
            // bound, not an arbitrary number of worker invocations.
            while(PidPerformance.screen.active && now-began<120000L && passes++<1000) {
                val sample=reader.read()
                assertTrue(reader.testing)
                assertNotNull(sample.fuelRate)
                assertNotNull(sample.rpm)
                assertNull(sample.hp)
            }
            assertEquals("Complete",PidPerformance.screen.message)
            assertTrue("Benchmark must finish within two simulated minutes",now-began<120000L)
            assertEquals(PidPerformance.screen.results.size,entries.count { !it.startsWith("mixed ") })
            assertEquals(3,entries.count { "status=SKIPPED reason=Needs P7" in it })
            assertTrue(entries.any { it.startsWith("mixed durationMs=") && "core=[010C, 010D, 01628E, 0104]" in it })
            assertTrue(PidPerformance.screen.results.any { it.command=="010C0D" && it.comparison=="NO DATA" })
            assertTrue(entries.any { it.startsWith("pid=0163 ") })
            assertTrue(PidPerformance.screen.results.any { it.command=="01628E" && it.ok>0 })
            assertTrue(PidPerformance.screen.results.any { it.command=="0163" && it.changes==0 })
            assertNotNull(reader.read().hp)
            assertFalse(reader.testing)
        } finally { PidPerformance.stop("cleanup") }
    }

    @Test fun liveInterleavingPublishesCompletePowerBeforeRoundEnd() {
        val link=Script()
        val elm=OfflineElm()
        var now=10000L
        link.overrideReply={ cmd ->
            now+=40L
            when {
                cmd=="ATDPN" -> "6"
                cmd.startsWith("AT") -> "OK"
                cmd=="01628E" || cmd=="01628E1" -> "7E8054162A58E87"
                cmd.length==5 && cmd.endsWith("1") -> elm.exchange(cmd.dropLast(1),1000L)
                else -> null
            }
        }
        val reader=NativeObd(link,true,{now},pause={},drive=true,preferred=6,plan={diagnostic}) { _,_,_ -> }
        reader.initialize()
        reader.awaitEngine { _,_,_ -> }
        val pulses=mutableListOf<ObdFrame>()
        reader.rules=AcquisitionRules(listOf("src/main/assets/","app/src/main/assets/")
            .map { java.io.File(it+"pids/acquisition.psv") }.first { it.isFile }.readText())
        val processing = PidProcessing()
        reader.publish={ _,raw -> processing.process(raw).let { if(it.hp!=null) pulses.add(it) } }
        repeat(4) { now+=600; reader.read() }
        assertTrue("01628E1" in link.calls)
        assertTrue(pulses.size>4)
        assertTrue(pulses.all { it.rpm!=null && it.torque!=null && it.trip.isEmpty() })
        assertTrue(pulses.zipWithNext().all { (a,b) ->
            a.sampledAt.getValue("engine.crank_horsepower")<b.sampledAt.getValue("engine.crank_horsepower")
        })
        assertEquals(1,link.calls.count { it=="0163" })
    }

    @Test fun retiredIgnitionCommandsAreNeverAttemptedDuringLiveDrive() {
        val link = Script()
        var now = 0L
        // The live reader learns counted commands and attempts torque batching.
        // Emulate those wire responses instead of letting the offline fixture throw.
        val counted = OfflineElm()
        link.overrideReply = { cmd -> when {
            cmd == "ATDPN" -> "6"
            cmd.startsWith("AT") -> "OK"
            cmd == "01628E1" -> "NO DATA"
            cmd == "01628E" -> "7E8054162A58E87"
            cmd.startsWith("01") && cmd.length == 5 && cmd.endsWith("1") ->
                counted.exchange(cmd.dropLast(1),1000L)
            else -> null
        } }
        val reader = NativeObd(link,true,{now},pause={},drive=true,preferred=6,plan={diagnostic}) { _,_,_ -> }
        reader.initialize()
        reader.awaitEngine { _,_,_ -> }
        repeat(12) {
            now += 1000L
            val sample = reader.read()
            assertNotNull(sample.rpm)
            assertNotNull(sample.seconds)
        }
        assertEquals(1,link.calls.count { it == "01628E1" })
        assertTrue(link.calls.count { it == "01628E" } > 2)
        assertFalse(link.calls.any { SourceIgnition.retired(it) })
        assertTrue(link.calls.contains("011F"))
    }

    @Test fun bcmWorksBeforeEngineResponderAndDelayedZeroSpeedIdentifiesEscalade() {
        val link = Script()
        var speed = "NO DATA"
        var rpm = "NO DATA"
        var now = 1000L
        link.overrideReply = { cmd -> when {
            cmd == "ATDPN" -> "7"
            cmd.startsWith("AT") -> "OK"
            cmd == "0100" -> "410080000001"
            cmd == "010C" || cmd == "010C1" -> rpm
            cmd == "010D" -> speed
            cmd == "22F085" -> "142AF1400462F08501"
            else -> "NO DATA"
        } }
        val reader = NativeObd(link,true,{now},pause={},drive=true,preferred=7) { _,_,_ -> }
        reader.initialize()
        assertNull(reader.awaitEngine { _,_,_ -> })
        assertEquals("P7 · Pending",reader.route)
        assertEquals(1,reader.sampleIgnition()?.byte)
        assertFalse("010D" in link.calls)
        assertEquals("ATSHDB33F1",link.calls.last())
        assertNull(reader.read().kph)
        now += 500L
        speed = "18DAF11103410D00"
        assertEquals(0.0,reader.read().kph!!,0.0)
        assertEquals("P7 · 18DAF111",reader.route)
        rpm = "18DAF11104410C144F"
        assertEquals(1299.75,reader.read().rpm!!,0.0)
        assertEquals(1,reader.sampleIgnition()?.byte)
        assertEquals(1,link.calls.count { it == "22F085" })
        speed = "18DAF11003410D20"
        assertNull(reader.read().kph)
        assertEquals("P7 · 18DAF111",reader.route)
    }

    @Test fun pendingEngineIgnoresUnrelatedMalformedAndAmbiguousReplies() {
        val link = Script()
        var reply = "NO DATA"
        link.overrideReply = { cmd -> when {
            cmd == "ATDPN" -> "7"
            cmd.startsWith("AT") -> "OK"
            cmd == "0100" -> "410080000001"
            cmd == "010C" -> reply
            else -> "NO DATA"
        } }
        val reader = NativeObd(link,true,{1000L},pause={},drive=true,preferred=7) { _,_,_ -> }
        reader.initialize()
        reader.awaitEngine { _,_,_ -> }
        for (bad in listOf("18DAF11804410C0908","18DAF11104410C09","18DAF11103410D00",
                "18DAF11004410C0908\r18DAF11104410C0908")) {
            reply = bad
            assertNull(reader.read().rpm)
            assertEquals("P7 · Pending",reader.route)
        }
        reply = "18 DA F1 10 04 41 0C 09 08"
        assertEquals(578.0,reader.read().rpm!!,0.0)
        assertEquals("P7 · 18DAF110",reader.route)
    }

    @Test fun bcmIgnitionReplacesOldQueriesWithoutDependingOnMotion() {
        val link = Script()
        var now = 1000L
        var response = "142AF1400462F08500"
        val traces = mutableListOf<Pair<String,String>>()
        link.overrideReply = { cmd -> when {
            cmd == "ATDPN" -> "7"
            cmd.startsWith("AT") -> "OK"
            cmd == "010C" || cmd == "010C1" -> "18DAF11004410C0908"
            cmd == "22F085" -> response
            else -> null
        } }
        val reader = NativeObd(link,true,{now},pause={},drive=true,preferred=7,
            trace={cmd,reply -> traces += cmd to reply}) { _,_,_ -> }
        reader.initialize()
        reader.awaitEngine { _,_,_ -> }
        link.calls.clear()
        val first = reader.sampleIgnition()!!
        assertEquals(0,first.byte)
        assertEquals("0x00 · Off",first.display)
        assertEquals(listOf("ATCP14","ATSHDA40F1","ATCRA142AF140","ATFCSH14DA40F1",
            "ATFCSD300000","ATFCSM1","22F085","ATFCSM0","ATCRA","ATCP18","ATSHDB33F1"),link.calls)
        assertTrue(traces.any { it.first == "IGNITION_F085" && it.second.contains("142AF1400462F08500") })
        now += 4999
        assertEquals(first,reader.sampleIgnition())
        assertEquals(1,link.calls.count { it == "22F085" })
        now++
        response = "142AF1400462F08502"
        assertEquals(2,reader.sampleIgnition()?.byte)
        assertEquals(2,link.calls.count { it == "22F085" })
        now += 5000
        response = "NO DATA"
        assertEquals(2,reader.sampleIgnition()?.byte)
        now += 999
        assertEquals(2,reader.sampleIgnition()?.byte)
        assertEquals(3,link.calls.count { it == "22F085" })
        now++
        response = "142AF1400462F08504"
        assertEquals(4,reader.sampleIgnition()?.byte)
        assertFalse(link.calls.any { SourceIgnition.retired(it) })
    }

    @Test fun failedBcmRestoreCannotResumeNormalPolling() {
        val link = Script()
        link.overrideReply = { cmd -> when {
            cmd == "ATDPN" -> "7"
            cmd == "ATCP18" -> "?"
            cmd.startsWith("AT") -> "OK"
            cmd == "010C" -> "18DAF11004410C0908"
            cmd == "22F085" -> "142AF1400462F08500"
            else -> null
        } }
        val reader = NativeObd(link,true,{100L},pause={},drive=true,preferred=7) { _,_,_ -> }
        reader.initialize()
        reader.awaitEngine { _,_,_ -> }
        try {
            reader.sampleIgnition()
            fail("Failed route restoration must invalidate the connection")
        } catch (_: GmRoute.RestoreException) {}
        assertEquals("ATSHDB33F1",link.calls.last())
    }

    @Test fun extendedDiscoveryAndPollingFallback() {
        assertEquals(listOf(6,7,0),NativeObd.order(6).take(3))
        assertEquals(7,NativeObd.order(null).first())
        assertNull(NativeObd.decode(Pid.RPM,"18DAF11104410C0908"))
        assertNull(NativeObd.decode(Pid.RPM,"18DAF11004410C09"))
        val link = Script()
        var headers = false
        var auto = false
        var batches = 0
        link.overrideReply = { cmd ->
            when {
                cmd == "ATSP0" -> { auto = true; "OK" }
                cmd == "ATH1" -> { headers = true; "OK" }
                cmd == "ATDPN" -> "A7"
                cmd.startsWith("AT") -> "OK"
                !auto -> "NO DATA"
                cmd == "010C" -> if (headers) "18 DA F1 10 04 41 0C 09 08" else "410C0908"
                cmd == "01628E" -> if (++batches == 1) "18DAF110054162A58E87" else "NO DATA"
                cmd.length == 5 -> "NO DATA"
                else -> OfflineElm().exchange(cmd,1000L).replace("7E8","18DAF110")
            }
        }
        val reader = NativeObd(link,true,{0L},pause={},plan={diagnostic}) { _,_,_ -> }
        reader.initialize()
        assertEquals(578.0,reader.awaitEngine { _,_,_ -> }!!,0.0)
        assertEquals("P7 · 18DAF110",reader.route)
        assertTrue("ATPC" in link.calls)
        val torque = reader.read().torque
        assertNotNull(torque)
        assertEquals(0,batches)
        repeat(3) { assertEquals(torque,reader.read().torque) }
        assertEquals(2,batches)
        assertEquals(1,link.calls.count { it == "010C1" })
        assertFalse("010D1" in link.calls)
    }

    @Test fun bothModesAcceptMotionAndIsolateMissingSpeed() {
        for (drive in listOf(false,true)) {
            val link = Script()
            var speed = "7E803410D20"
            link.overrideReply = { cmd -> when {
                cmd == "ATDPN" -> "6"
                cmd.startsWith("AT") -> "OK"
                cmd == "010D" -> speed
                cmd.length > 4 -> "NO DATA"
                else -> null
            } }
            val reader = NativeObd(link,true,{0L},pause={},drive=drive,preferred=6) { _,_,_ -> }
            reader.initialize()
            reader.awaitEngine { _,_,_ -> }
            assertEquals(32.0,reader.read().kph!!,0.0)
            speed = "7E803410D00"
            assertEquals(0.0,reader.read().kph!!,0.0)
            speed = "7E803410D20"
            assertEquals(32.0,reader.read().kph!!,0.0)
            speed = "NO DATA"
            repeat(4) {
                val frame = reader.read()
                assertNull(frame.kph)
                assertNotNull(frame.rpm)
            }
        }
    }

    @Test fun savedDashboardIdsResolveWithoutRewritingOrGuessingCustomEquations() {
        val sample = ObdFrame(1200.0,80.0,50.0,30.0,180.0,41.0,mapOf("0e,0" to -12.0))
        val f = NativeFeed.Frame(sample,100L,1000L)
        assertEquals(1200.0,f.value("torque_0c,0")!!,0.0)
        assertEquals(1200.0,f.value("010C,0")!!,0.0)
        assertEquals(80.0,f.value("0d,0")!!,0.0)
        assertEquals(41.0,f.value("torque_e15b07,-2138499810")!!,0.0)
        assertEquals(180.0,f.value("e1a236,1880094478")!!,0.0)
        assertEquals(-12.0,f.value("0E,0")!!,0.0)
        assertNull(f.value("e1a236,0"))
        assertNull(f.value("221c1b,-318725782"))
        assertTrue(f.fresh(2100L))
        assertFalse(f.fresh(2101L))
        assertEquals(-12.0,NativeObd.decode(Pid.TIMING,"7E803410E68")!!,0.0)
        assertEquals(100.0,NativeObd.decode(Pid.PEDAL,"18DAF111034149FF","18DAF111")!!,0.0)
    }

    @Test fun offlineSoakAndReferenceCaching() {
        val link = Script()
        val reader = NativeObd(link,false,{0L},plan={diagnostic}) { _,_,_ -> }
        reader.initialize()
        repeat(1000) { i ->
            val f = reader.read()
            val rpm = 650.0+((i+1)%12)*125
            assertEquals(rpm,f.rpm!!,0.0)
            assertEquals(0.0,f.kph!!,0.0)
            assertEquals(121.0+i,f.seconds!!,0.0)
            assertEquals(72*100.0/255,f.load!!,0.0001)
            val torque = 0.30*528*0.737562
            assertEquals(torque,f.torque!!,0.0001)
            assertEquals(torque*rpm/5252,f.hp!!,0.0001)
        }
        assertEquals(1,link.calls.count { it == "0163" })
        assertEquals(listOf("ATE0","ATL0","ATH1","ATTP6"),link.calls.take(4))
        assertTrue(link.calls.drop(4).all { it in Pid.values().map { p -> p.command } })
    }

    @Test fun engineOnlyAndCorrectLengths() {
        for (bad in listOf("NO DATA","7E8 03 41 0C 10","7E9 04 41 0C 10 00",
            "7E8 04 41 0C GG 00","7E8 04 41 0D 10 00","7E8 03 7F 01 12",
            "7E8 04 41 0C 10 00\r7E8 04 41 0C 20 00"))
            assertNull(NativeObd.decode(Pid.RPM,bad))
        assertEquals(1024.0,NativeObd.decode(Pid.RPM,"010C\rSEARCHING...\r7E804410C1000AAAAAA\r")!!,0.0)
        assertNull(NativeObd.decode(Pid.FRICTION,"7E803418EFF"))
        assertNull(NativeObd.decode(Pid.REFERENCE,"7E80441630000"))
    }

    @Test fun movingFirstFrameContinuesPolling() {
        val link = Script()
        link.overrideReply = { if (it == "010D") "7E803410D01" else null }
        val frame = NativeObd(link,true,{0L}) { _,_,_ -> }.read()
        assertEquals(1.0,frame.kph!!,0.0)
        assertNotNull(frame.rpm)
    }

    @Test fun speedMissDoesNotDelayOrCancelOtherRequests() {
        val link = Script()
        var tries = 0
        link.overrideReply = { cmd ->
            if (cmd != "010D") null else when (++tries) {
                1 -> "NO DATA"
                2 -> throw AdapterTimeoutException("speed")
                3 -> "7E803410DGG"
                else -> "7E803410D00"
            }
        }
        val reader = NativeObd(link,true,{0L},pause={error("No speed retry delay")}) { _,_,_ -> }
        repeat(3) {
            val frame = reader.read()
            assertNull(frame.kph)
            assertFalse("010D" in frame.sampledAt)
            assertNotNull(frame.rpm)
        }
        assertEquals(0.0,reader.read().kph!!,0.0)
        assertEquals(4,tries)
    }

    @Test fun coolantDecodingKeepsZeroAndRejectsWrongPid() {
        assertEquals(-40.0,NativeObd.decode(Pid.COOLANT,"7E803410500")!!,0.0)
        assertNull(NativeObd.decode(Pid.COOLANT,"7E803410D00"))
    }

    @Test fun lateEcuAndZeroRpmAreValid() {
        val link = Script()
        var now = 0L
        link.overrideReply = { cmd -> when {
            cmd.startsWith("AT") -> "OK"
            cmd == "010C" && now >= 44000L -> "7E804410C0000"
            else -> "NO DATA"
        } }
        val reader = NativeObd(link,true,{now},pause={ now+=it }) { _,_,_ -> }
        reader.initialize()
        assertEquals(0.0,reader.awaitEngine { _,_,_ -> }!!,0.0)
        assertEquals(44000L,now)
        assertFalse(link.calls.contains("010D"))
    }

    @Test fun unsignedBitmapAndRpmCanQualifySeparately() {
        for (rpmOnly in listOf(true,false)) {
            val link = Script()
            link.overrideReply = { cmd -> when {
                cmd.startsWith("AT") -> "OK"
                cmd=="0100" && !rpmOnly -> "7E8 06 41 00 BE 3F A8 13"
                cmd=="010C" && rpmOnly -> "7E8 04 41 0C 09 08"
                else -> "NO DATA"
            } }
            val reader = NativeObd(link,true,{0L},pause={}) { _,_,_ -> }
            reader.initialize()
            val rpm = reader.awaitEngine { _,_,_ -> }
            if (rpmOnly) assertEquals(578.0,rpm!!,0.0) else assertNull(rpm)
        }
    }

    @Test fun fullWaitRejectsUnrelatedEcu() {
        val link = Script()
        var now = 0L
        link.overrideReply = { if (it.startsWith("AT")) "OK" else "7E9 04 41 0C 09 08" }
        val reader = NativeObd(link,true,{now},pause={ now+=it }) { _,_,_ -> }
        reader.initialize()
        try { reader.awaitEngine { _,_,_ -> }; fail() }
        catch (e: IOException) { assertEquals("ECU not responding",e.message) }
        assertEquals(94000L,now)
        assertEquals(45,link.calls.count { it=="0100" })
        assertFalse(link.calls.contains("0105"))
    }

    @Test fun noStalePowerAcrossRounds() {
        val link = Script()
        var now = 0L
        val reader = NativeObd(link,true,{now},plan={diagnostic}) { _,_,_ -> }
        assertNotNull(reader.read().hp)
        link.overrideReply = { if (it == "018E") "NO DATA" else null }
        assertNull(reader.read().hp)
        link.overrideReply = { if (it == "0162") now+=501; null }
        assertNull(reader.read().torque)
        link.overrideReply = { if (it == "010C") "7E804410C0000" else null }
        assertNull(reader.read().hp)
    }

    @Test fun promptAndOverflow() {
        val buffer = PromptBuffer(maxChars = 30)
        buffer.append("7E804".toByteArray())
        buffer.append("410C1000>".toByteArray())
        assertEquals("7E804410C1000",buffer.awaitReply("010C",100L) { null })
        buffer.append("A".repeat(40).toByteArray())
        try { buffer.awaitReply("010C",100L) { null }; fail() }
        catch (e: IOException) { assertEquals(TOO_MUCH_FROM_ADAPTER,e.message) }
    }
}
