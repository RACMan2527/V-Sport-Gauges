package com.aatorque.stats

import com.aatorque.stats.obd.ObdTransport
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class EscaladeCandidatesTest {
    private fun asset(path: String) = listOf("src/main/assets/","app/src/main/assets/")
        .map { File(it+path) }.first { it.isFile }.readText()
    private val data = asset(EscaladeCandidates.DATA)
    private val vectors = asset(EscaladeCandidates.CASES)
    private val catalog = EscaladeCandidates.load(data,vectors)

    @Test fun offlineQualification() {
        assertEquals(25,vectors.trim().lines().size)
        assertEquals(12,catalog.entries.count { it.origin != "Torque" })
        val odometer = catalog.entries.single { it.origin == "ESC_ODO" }
        assertNull(odometer.sample("142AF11A0762448F0FFFFFFF"))
        assertEquals(123305.0,odometer.sample("142AF11A0762448F00786A40")!!,0.0)
        try { EscaladeCandidates.load(data,vectors.replace("123305","123306")); fail() }
        catch (_: IllegalArgumentException) {}
        try { EscaladeCandidates.load(data.replace("221C1B","22207E"),vectors); fail() }
        catch (_: IllegalArgumentException) {}
    }

    @Test fun ownerDefinitionsFirstAndRejectAmbiguousFrames() {
        val (oil,temp,trans) = catalog.entries.take(3)
        assertTrue(catalog.entries.take(3).all { it.route == null })
        assertEquals(23.206,oil.sample("18DAF11104621C1B28")!!,0.0001)
        assertEquals(100.0,temp.sample("18DAF111046211548C")!!,0.0)
        assertEquals(81.0,trans.sample("18DAF1180462194079")!!,0.0)
        assertNull(trans.sample("18DAF1180462194079\r18DAF1110462194079"))
        assertNull(trans.sample("18DAF1180462194179"))
        assertNull(trans.sample("18DAF1180362194079"))
    }

    @Test fun oneProbePerStationaryFrameAndNeverInDrive() {
        for (drive in listOf(true,false)) {
            var queries = 0
            val link = object : ObdTransport by OfflineElm() {
                override fun exchange(command: String, timeoutMs: Long): String = when {
                    command == "0100" -> "4100BE3FA813"
                    command == "ATDPN" -> "7"
                    command.startsWith("AT") -> "OK"
                    command == "221C1B" -> { queries++; "18DAF11104621C1B28" }
                    else -> OfflineElm().exchange(command,timeoutMs).replace("7E8","18DAF111")
                }
            }
            val reader = NativeObd(link,true,{0L},pause={},drive=drive) { _,_,_ -> }
            reader.initialize()
            reader.awaitEngine { _,_,_ -> }
            val oil = catalog.entries.first()
            try { reader.parkedProbe(oil); fail() } catch (_: IllegalStateException) {}
            reader.read()
            if (!drive) assertNotNull(oil.sample(reader.parkedProbe(oil)))
            try { reader.parkedProbe(oil); fail() } catch (_: IllegalStateException) {}
            assertEquals(if (drive) 0 else 1,queries)
        }
    }
}
