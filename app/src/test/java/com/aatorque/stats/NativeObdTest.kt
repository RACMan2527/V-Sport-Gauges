package com.aatorque.stats

import com.aatorque.stats.NativeObd.Pid
import com.aatorque.stats.obd.*
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class NativeObdTest {
    private class Script : ObdTransport by OfflineElm() {
        val calls = mutableListOf<String>()
        var overrideReply: (String) -> String? = { null }
        private val elm = OfflineElm()
        override fun exchange(command: String, timeoutMs: Long): String {
            calls += command
            return overrideReply(command) ?: elm.exchange(command,timeoutMs)
        }
    }

    @Test fun offlineSoakAndReferenceCaching() {
        val link = Script()
        val reader = NativeObd(link,false,{0L}) { _,_,_ -> }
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

    @Test fun stopOnMovementOrMissingSpeed() {
        for (reply in listOf("7E803410D01","NO DATA")) {
            val link = Script()
            link.overrideReply = { reply }
            try { NativeObd(link,true,{0L}) { _,_,_ -> }.read(); fail() } catch (_: IOException) {}
            assertEquals(listOf("010D"),link.calls)
        }
    }

    @Test fun missingSpeedReportsReasonBeforeStop() {
        val link = Script()
        link.overrideReply = { "NO DATA" }
        val failures = mutableListOf<String>()
        val reader = NativeObd(link,true,{0L},{ cmd, raw -> failures.add("$cmd $raw") }) { _,_,_ -> }
        try { reader.read(); fail() } catch (e: IOException) { assertEquals("Speed unavailable",e.message) }
        assertEquals(listOf("010D NO DATA"),failures)
    }

    @Test fun firstSpeedFallbackRequiresConfirmedZero() {
        for (second in listOf("NO DATA", "7E8 03 41 0D 01", "7E8 03 41 0D 00")) {
            val link = Script()
            var tries = 0
            link.overrideReply = { cmd ->
                when {
                    cmd.startsWith("AT") -> "OK"
                    cmd == "010D" -> if (tries++ == 0) "NO DATA" else second
                    else -> null
                }
            }
            val reader = NativeObd(link,true,{0L},pause={}) { _,_,_ -> }
            reader.initialize()
            if (second.endsWith(" 00")) assertNotNull(reader.read().rpm)
            else {
                try { reader.read(); fail() } catch (_: IOException) {}
                assertEquals(List(if (second == "NO DATA") 6 else 2) { "010D" },link.calls.filter { it.startsWith("01") })
            }
            assertEquals(listOf("ATSH7DF","010D","ATSH7E0","010D"),link.calls.drop(5).take(4))
        }
    }

    @Test fun parkedAccWaitsAndOnlyRequestsCoolant() {
        val link = Script()
        var now = 0L
        val times = mutableListOf<Long>()
        link.overrideReply = { cmd ->
            if (cmd.startsWith("AT")) "OK" else {
                assertEquals("0105",cmd)
                times.add(now)
                if (times.size < 3) "NO DATA" else "7E8 03 41 05 5A"
            }
        }
        val reader = NativeObd(link,true,{now},pause={ now+=it }) { _,_,_ -> }
        reader.initialize()
        assertEquals(50.0,reader.parkedCoolantC(),0.0)
        assertEquals(listOf(4000L,6000L,8000L),times)
        assertEquals(-40.0,NativeObd.decode(Pid.COOLANT,"7E803410500")!!,0.0)
        assertNull(NativeObd.decode(Pid.COOLANT,"7E803410D00"))
    }

    @Test fun sleepingEcuEndsAfterSixCoolantRequests() {
        val link = Script()
        link.overrideReply = { if (it.startsWith("AT")) "OK" else "NO DATA" }
        val reader = NativeObd(link,true,{0L},pause={}) { _,_,_ -> }
        reader.initialize()
        try { reader.parkedCoolantC(); fail() }
        catch (e: IOException) { assertEquals("No coolant reply",e.message) }
        assertEquals(List(6) { "0105" },link.calls.filter { it.startsWith("01") })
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
        val reader = NativeObd(link,true,{now}) { _,_,_ -> }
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
