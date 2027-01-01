package com.aatorque.stats

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class PidSeparationTest {
    @Test fun physicalFrameHasNoDerivedChannels() {
        val names = PhysicalFrame::class.java.declaredFields
            .filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }.map { it.name }.toSet()
        assertEquals(setOf("rpm","kph","seconds","load","extra","enhanced","sampledAt",
            "sessionAt","group","fuel"),names)
        assertEquals(PhysicalFrame::class.java,NativeObd::class.java.getDeclaredMethod("acquire").returnType)
    }

    @Test fun processingPreservesPhysicalTimesAndDoesNotRenewCachedFuel() {
        val processor = PidProcessing()
        val direct = NativeSchedule.Sample(12.0,100L)
        val maf = NativeSchedule.Sample(10.0,200L)
        val raw = PhysicalFrame(950.0,0.0,sampledAt=mapOf("010C" to 190L),
            fuel=FuelInputs(direct,maf,true,220L))
        val first = processor.process(raw)
        assertEquals(190L,first.sampledAt.getValue("010C"))
        assertEquals(100L,first.ecuFuelRate!!.at)
        assertEquals(200L,first.mafFuelRate!!.at)
        assertEquals(NativeFuelRate.Source.BLEND,first.fuelRate!!.source)
        fun later(at: Long) = processor.process(raw.copy(fuel=raw.fuel!!.copy(at=at)))
        assertEquals(first.fuelRate,later(1000L).fuelRate)
        assertEquals(NativeFuelRate.Source.ESTIMATED_MAF_0110,later(2101L).fuelRate!!.source)
        assertNull(later(2201L).fuelRate)
        assertNull(processor.process(raw.copy(rpm=0.0)).mafFuelRate)
    }

    @Test(timeout=5000) fun slowConsumerDoesNotRunOnReaderAndCloseDrainsInOrder() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val values = mutableListOf<Int>()
        val producer = Thread.currentThread()
        val worker = OrderedPidWorker(3)
        try {
            worker.submit {
                check(Thread.currentThread() !== producer)
                entered.countDown()
                check(release.await(3,TimeUnit.SECONDS))
                values.add(0)
            }
            assertTrue(entered.await(2,TimeUnit.SECONDS))
            repeat(3) { i -> worker.submit { values.add(i+1) } }
            assertTrue(values.isEmpty())
        } finally {
            release.countDown()
            worker.close()
        }
        assertEquals(listOf(0,1,2,3),values)
    }

    @Test fun workerFailureReachesOwner() {
        val worker = OrderedPidWorker()
        worker.submit { error("consumer") }
        val failure = assertThrows(IllegalStateException::class.java) { worker.close() }
        assertEquals("consumer",failure.cause?.message)
    }
}
