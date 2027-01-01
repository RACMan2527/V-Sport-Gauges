package com.aatorque.stats

import com.aatorque.stats.NativeObd.Pid
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class NativeAcquisitionTest {
    private fun asset(name: String) = listOf("src/main/assets/","app/src/main/assets/")
        .map { File(it+name) }.first { it.isFile }.readText()
    private val catalog = UniversalPidCatalog.parse(asset(UniversalPidCatalog.ASSET))
    private val rules = AcquisitionRules(asset("pids/acquisition.psv"))
    private val plan = DashboardAssociations(catalog,setOf("engine.crank_horsepower","engine.crank_torque","engine.rpm","vehicle.speed"))

    @Test fun configuredViewsKeepVerifiedSamplesWithoutCreatingOwners() {
        val manager = PidDataManager()
        val source = SourceCatalog(manager)
        source.loadDefinitions(asset(UniversalPidCatalog.ASSET))
        val ids = setOf("05,0","221154,1981320","221940,1981320")
        source.configureDashboards(ids)
        val before = requireNotNull(source.nativePlan)
        assertTrue(before.bindings.keys.containsAll(ids))
        assertTrue(before.gmDemand.containsAll(setOf("engine.oil_temp","transmission.temperature")))
        assertTrue(manager.activeGaugePids().isEmpty())
        val frame = NativeFeed.Frame(ObdFrame(850.0,0.0,extra=mapOf("0105" to 80.0),
            sampledAt=mapOf("0105" to 100L)),120L,10020L)
        val batch = SourceBatch(before,frame)
        val sub = manager.subscribe("gauge:foreground",ids)
        assertSame(before,source.nativePlan)
        assertTrue(batch.freshForGauge("05,0",2100L))
        assertFalse(batch.freshForGauge("05,0",2101L))
        assertFalse(batch.freshForGauge("221940,1981320",150L))
        assertEquals(10000L,batch.times(arrayOf("05,0")).single())
        sub.close()
        assertSame(before,source.nativePlan)
        source.configureDashboards(emptySet())
        assertFalse("221940,1981320" in requireNotNull(source.nativePlan).bindings)
    }

    @Test fun probeSamplesKeepRealTimestampsAndDoNotRefreshOnMissingReplies() {
        val cache=ProbeSamples()
        val pack=ProbeTarget("010C0D",listOf("RPM","Speed"),listOf(Pid.RPM,Pid.SPEED))
        cache.capture(pack,listOf(1500.0,35.0),100L)
        assertEquals(100L,cache.sample("010D",600L,500L)!!.at)
        assertNull(cache.sample("010D",601L,500L))
        cache.capture(pack,null,700L)
        assertEquals(100L,cache.sample("010C",800L)!!.at)
        assertNull(cache.sample("010C",2101L))
        cache.capture(pack,listOf(0.0,0.0),2200L)
        assertEquals(0.0,cache.sample("010D",2200L)!!.value,0.0)
        cache.clear()
        assertNull(cache.sample("010C",2200L))
    }

    @Test fun supportPlannerUsesMeasuredPackWithoutRepeatingAttemptedSlots() {
        val maf=ProbeTarget("0110",listOf("MAF"),listOf(Pid.MAF))
        val runtime=ProbeTarget("011F",listOf("Runtime"),listOf(Pid.RUNTIME))
        val d=ProbeTarget("01101F",listOf("MAF","Runtime"),listOf(Pid.MAF,Pid.RUNTIME))
        val singles=listOf(maf,runtime).associateBy { it.command }
        val profile=BundleProfile.baseline
        assertEquals(listOf(d),BundleSupport.choose(listOf("0110","011F"),listOf(d),singles,profile,emptySet()))
        assertEquals(emptyList<ProbeTarget>(),BundleSupport.choose(listOf("0110","011F"),listOf(d),singles,profile,
            setOf("0110","011F")))
        // A cheaper pack can include an extra value, but no pack is selected
        // just because it has more members or an unqualified timing.
        assertEquals(listOf(d),BundleSupport.choose(listOf("0110"),listOf(d),singles,profile,emptySet()))
        assertEquals(listOf(maf,runtime),BundleSupport.choose(listOf("0110","011F"),listOf(d),singles,null,emptySet()))
        val expensive=profile.copy(samples=profile.samples+("01101F" to BundleProfile.Cost(3,3,300,350,0,"","")))
        assertEquals(listOf(maf,runtime),BundleSupport.choose(listOf("0110","011F"),listOf(d),singles,expensive,emptySet()))
    }

    @Test fun replyStatusSeparatesLatencyExpiryAndTransportFailure() {
        val meter = ReplyMeter()
        meter.configure(listOf(ProbeTarget("0105",listOf("Coolant"))))
        fun status(now: Long) = meter.rows(now).single().status
        meter.attempt("0105",100L,40L,null)
        assertEquals("Responding",status(1100L))
        assertEquals("Overdue",status(1101L))
        assertEquals("Overdue",status(2100L))
        assertEquals("Expired",status(2101L))
        meter.attempt("0105",2150L,40L,"Missing")
        assertEquals("Missing",status(2150L))
        meter.attempt("0105",2200L,40L,null)
        assertEquals("Responding",status(2200L))
        assertNull(meter.rows(2200L).single().interval)
        assertEquals(1,meter.rows(2200L).single().failures)
        meter.attempt("0105",2700L,40L,null)
        assertEquals(500.0,meter.rows(2700L).single().interval!!,0.0)
        assertEquals("Responding",status(2700L))
    }

    @Test fun acquiredButBelowTargetIsNotAnOverdueReply() {
        val meter=ReplyMeter()
        meter.configure(listOf(ProbeTarget("010C",listOf("RPM"),targetMs=200L),
            ProbeTarget("0163",listOf("Reference"),targetMs=0L)))
        repeat(20) { meter.attempt("010C",100L+it*320L,75L,null) }
        meter.attempt("0163",100L,45L,null)
        fun rpm(at:Long)=meter.rows(at).first()
        val last=100L+19*320L
        assertEquals("Below target",rpm(last+220).status)
        assertEquals("Below target",rpm(last+320).status)
        assertEquals("Overdue",rpm(last+481).status)
        assertEquals("Expired",rpm(last+2001).status)
        assertEquals("Session",meter.rows(last+12000).last().status)
        meter.attempt("010C",last+2100,50L,"Missing")
        assertEquals("Missing",rpm(last+2100).status)
        assertEquals("Missing",rpm(last+15000).status)
    }

    @Test fun promotionHonorsRetryAndProtectsOlderSamples() {
        val schedule = NativeSchedule()
        schedule.record("hidden",1.0,100L,2000L)
        schedule.record("selected",2.0,900L,1000L)
        schedule.record("failed",null,900L,1000L)
        val selected = setOf("selected","failed")
        schedule.promote(selected,1200L)
        assertEquals(listOf("hidden","selected"),schedule.protect(
            listOf("selected","failed","hidden"),1200L,1100L,selected))
        assertEquals(900L,schedule.sample("selected",1200L)!!.at)
    }

    @Test fun overviewDropsOnlyExpiredInputsAndRecomputesTheBlend() {
        val pair = AcquisitionStatus.FuelInputs(NativeFuelRate.direct(5.0,100L),
            NativeFuelRate.estimate(5.0,300L))
        assertEquals(NativeFuelRate.Source.BLEND,pair.effective(2100L)?.source)
        assertNull(pair.current(2101L).ecu)
        assertEquals(pair.maf,pair.effective(2101L))
        assertNull(pair.effective(2301L))
    }

    @Test fun ignitionDetourHasOneDelayedRetryThenRequiresReset() {
        val recovery = IgnitionRecovery()
        recovery.failed(500L)
        assertFalse(recovery.allowed(60499L))
        assertTrue(recovery.allowed(60500L))
        recovery.failed(61000L)
        assertFalse(recovery.allowed(500000L))
        recovery.reset()
        assertTrue(recovery.allowed(500001L))
    }

    @Test fun wallClockAdjustmentDoesNotRetimestampCachedSamples() {
        val speed=arrayOf("vehicle.speed")
        val sample=ObdFrame(600.0,40.0,sampledAt=mapOf("010D" to 90L))
        val old=SourceBatch(plan,NativeFeed.Frame(sample,100L,1100L))
        val cached=SourceBatch(plan,NativeFeed.Frame(sample,200L,1170L),old,false)
        assertEquals(1090L,cached.times(speed).single())
        val fresh=SourceBatch(plan,NativeFeed.Frame(sample.copy(sampledAt=mapOf("010D" to 299L)),300L,1270L),cached,false)
        assertEquals(1269L,fresh.times(speed).single())
        val off=SourceBatch(plan,NativeFeed.Frame(ObdFrame(null,null),400L,1370L),fresh,false)
        assertFalse(off.hasSample(speed.single()))
    }

    @Test fun onlyDemandedInputsAndOneFramePayloads() {
        val graph = plan.calculations
        assertEquals(setOf(Pid.ACTUAL,Pid.FRICTION,Pid.RPM),graph.group)
        assertEquals(setOf(Pid.REFERENCE),graph.session)
        val pair = rules.packets(graph,graph.group.sortedBy { it.command }).single()
        assertEquals("01628E",NativePackets.command(pair))
        val values = NativePackets.decode(pair,"41628B8E8A",graph)!!
        assertEquals(14.0,values.getValue(Pid.ACTUAL),0.0)
        assertEquals(13.0,values.getValue(Pid.FRICTION),0.0)
        assertNull(NativePackets.decode(pair,"418E8A628B",graph))
        assertNull(NativePackets.decode(pair,"41628B8E",graph))
        assertNull(NativePackets.decode(pair,"4162FF8E8A",graph))
        assertTrue(rules.packets(graph,listOf(Pid.LOAD,Pid.COOLANT)).isEmpty())
        assertTrue(rules.packets(graph,listOf(Pid.THROTTLE,Pid.LOAD,Pid.SPEED)).isEmpty())
    }

    @Test fun incrementalPowerDoesNotRetimestampSpeedOrRepublishAtRoundEnd() {
        val first=SourceBatch(plan,NativeFeed.Frame(ObdFrame(600.0,40.0,
            sampledAt=mapOf("010C" to 90L,"010D" to 80L)),100L,1100L))
        val pulse=ObdFrame(700.0,null,torque=40.0,hp=5.33,
            sampledAt=mapOf("010C" to 180L,"engine.crank_torque" to 180L,"engine.crank_horsepower" to 180L))
        val next=SourceBatch(plan,NativeFeed.Frame(pulse,200L,1200L),first)
        assertEquals(1080L,next.times(arrayOf("vehicle.speed")).single())
        assertEquals(1180L,next.times(arrayOf("engine.crank_horsepower")).single())
        assertFalse("vehicle.speed" in next.changes(first))
        val end=SourceBatch(plan,NativeFeed.Frame(pulse.copy(kph=40.0,
            sampledAt=pulse.sampledAt+("010D" to 80L)),300L,1300L))
        assertTrue(end.changes(next).isEmpty())
    }

    @Test fun exactCadenceAndBatchCreditAreIndependentOfTimingAdvance() {
        val p=DashboardAssociations(catalog,setOf("engine.load","engine.throttle","engine.pedal_d","engine.timing"))
        val targets=ProbeTarget.plan(p,rules,null,false)
        val batch=targets.single { it.standard.size==2 }
        assertEquals(setOf(Pid.LOAD,Pid.PEDAL),batch.standard.toSet())
        assertFalse(targets.any { it.command=="22009D" || it.command=="0162" })
        val meter=ReplyMeter()
        meter.configure(targets)
        for (i in 0..40) meter.attempt(batch.command,i*300L,40L,null)
        for(now in listOf(10000L,11000L,12000L)) {
            val rows=meter.rows(now)
            for (pid in batch.standard) {
                val row=rows.single { it.command==pid.command }
                assertEquals("Responding",row.status)
                assertEquals(300.0,row.interval!!,0.01)
                assertEquals(1000.0/300,row.hz!!,0.0001)
                assertEquals(40L,row.response!!)
            }
            assertEquals("Awaiting",rows.single { it.command=="010E" }.status)
        }
        meter.attempt("010E1",12010L,300L,"Missing")
        assertEquals("Missing",meter.rows(12010L).single { it.command=="010E" }.status)
        assertEquals("Expired",meter.rows(23000L).single { it.command=="0104" }.status)
    }

    @Test fun fixedPerformanceSecondsIncludeSkippedEvaluationWindows() {
        val m=NativeRates(rules)
        val ids=setOf("engine.rpm","engine.actual_torque_percent","engine.friction_torque_percent")
        m.configure(ids,0L)
        repeat(5) { m.accept(ids,it*200L) }
        m.tick(3000L,true)
        assertEquals(100.0/3,NativeRates.latest.achieved!!,0.001)
        NativeRates.reset()
    }

    @Test fun movingTestCountsConstantRepliesButOnlyDistinctValueTransitions() {
        val target=ProbeTarget("0104",listOf("Load"),listOf(Pid.LOAD))
        PidPerformance.start()
        try {
            val job=PidPerformance.run!!
            assertNull(job.next(listOf(target),false,0L))
            assertEquals(target,job.next(listOf(target),true,1000L))
            val rows=listOf(5.0,5.0,6.0,6.0,7.0).mapIndexed { i,v ->
                PidPerformance.Reading(1000L+i*50L,45L,listOf(v))
            }
            job.finish(rows,false) { fail() }
            repeat(3) { job.finish(rows,true) {} }
            val result=PidPerformance.screen.results.single()
            assertEquals(15,result.ok)
            assertEquals(6,result.changes)
            assertEquals(50L,result.interval!!)
            assertEquals(100L,result.changeInterval!!)
            assertFalse(PidPerformance.screen.active)
        } finally { PidPerformance.stop("cleanup") }
    }

    @Test fun slowSensorProtectionRespectsBackoffAndValidity() {
        val queue=NativeSchedule()
        queue.record("temp",60.0,0L,1250L)
        assertTrue(queue.protect(listOf("temp"),700L,1100L).isEmpty())
        assertEquals(listOf("temp"),queue.protect(listOf("temp"),950L,1100L))
        queue.record("temp",null,960L,1250L)
        assertTrue(queue.protect(listOf("temp"),1050L,1100L).isEmpty())
        assertNull(queue.sample("temp",2001L))
    }

    @Test fun addingTemperaturesKeepsCrankWindow() {
        val monitor = NativeRates(rules)
        val inputs = setOf("engine.rpm","engine.actual_torque_percent","engine.friction_torque_percent")
        monitor.configure(inputs,0L)
        for (i in 1..5) monitor.accept(inputs,i*200L)
        monitor.configure(inputs + "engine.coolant",1050L)
        monitor.tick(1100L,true)
        val rows = NativeRates.latest.rows.associateBy { it.name }
        assertEquals(5.0,rows.getValue("Performance").hz!!,0.001)
        assertNull(rows.getValue("Thermal").hz)
        NativeRates.reset()
    }

    @Test fun rateCountsSetsNotIndividualResponsesAndResetsOnRecovery() {
        val monitor=NativeRates(rules)
        val inputs=setOf("engine.rpm","engine.actual_torque_percent","engine.friction_torque_percent")
        monitor.configure(inputs,0L)
        for (second in 1..10) {
            monitor.accept(inputs,second*1000L)
            monitor.tick(second*1000L,true)
        }
        assertTrue(NativeRates.latest.alert)
        assertEquals(1.0,NativeRates.latest.rows.single().hz!!,0.0)
        for (second in 11..15) {
            for (i in 1..5) monitor.accept(inputs,(second-1)*1000L+i*200L)
            monitor.tick(second*1000L,true)
        }
        assertFalse(NativeRates.latest.alert)
        NativeRates.reset()
    }

    @Test fun measuredScheduleTargetsAreFixedAndRealMissesRemainVisible() {
        val seed=BundleProfile.baseline
        val all=ProbeTarget.benchmarkPlan(emptyList(),plan.calculations,
            GmAcquisition(EscaladeCandidates.load(asset(EscaladeCandidates.DATA),asset(EscaladeCandidates.CASES)),true,true),7)
        val restored=requireNotNull(BundleProfile.decode(seed.encode()))
        assertEquals(seed,restored)
        val rotation=requireNotNull(PidPerformance.Mixed.calibrated(restored,all,emptyList(),setOf("010C0D628E0449")))
        assertEquals(listOf("010C0D628E0449","221C1B1154","22199A1940"),rotation.core.map { it.command })
        assertEquals(listOf("01110E101F052F","22005E"),rotation.background.map { it.command })
        val monitor=NativeRates(rules)
        val ids=setOf("engine.rpm","engine.actual_torque_percent","engine.friction_torque_percent")
        monitor.configure(ids,0L)
        monitor.meter.configure(all.filter { it.command in setOf("010C","0110") })
        monitor.setPlan(rotation,restored.reportedHz,plan.calculations,0L)
        repeat(60) { i ->
            val now=i*300L
            monitor.accept(ids,now)
            monitor.meter.attempt("010C",now,74L,null)
            if(i%2==0) monitor.meter.attempt("0110",now,78L,null)
            monitor.tick(now,true)
        }
        val result=NativeRates.latest
        assertEquals(3.41,result.performanceGoal,0.001)
        assertEquals(3,result.minimumSets)
        assertFalse(result.alert)
        assertEquals("Responding",result.physical.first { it.command=="010C" }.status)
        assertEquals(1.705,result.physical.first { it.command=="0110" }.targetHz!!,0.001)
        monitor.meter.attempt("010C",18000L,300L,"Missing")
        assertEquals("Missing",monitor.meter.rows(18000L).first { it.command=="010C" }.status)
        assertEquals("Expired",monitor.meter.rows(21001L).first { it.command=="0110" }.status)
        for(i in 18..30) monitor.tick(i*1000L,true)
        assertTrue(NativeRates.latest.alert)
        NativeRates.reset()
    }
}
