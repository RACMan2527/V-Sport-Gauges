package com.aatorque.stats

import com.aatorque.stats.obd.ObdTransport
import java.io.IOException

/** Physical values in native units. A failed command never reuses another round's value. */
internal data class ObdFrame(val rpm: Double?, val kph: Double?, val seconds: Double? = null,
    val load: Double? = null, val torque: Double? = null, val hp: Double? = null)

internal interface ObdSource { fun read(): ObdFrame }

/** Compare against the manager's existing Torque samples without another IPC call. */
internal object TorqueFrameSource : ObdSource {
    override fun read(): ObdFrame {
        val now = android.os.SystemClock.elapsedRealtime()
        val samples = PidSampleCache.generation()?.let { PidSampleCache.coreSnapshot(it).latest }
        fun fresh(id: String): Double? {
            val s = samples?.get(id) ?: return null
            if (s.quality == PidValidator.Quality.SUSPECT ||
                (s.ageMs(now) ?: Long.MAX_VALUE) !in 0L..s.freshnessLimitMs) return null
            return s.value?.takeIf { it.isFinite() }
        }
        return ObdFrame(fresh(CorePidInventory.RPM),fresh(CorePidInventory.OBD_SPEED),
            load=fresh(CorePidInventory.ENGINE_LOAD))
    }
}

internal class NativeObd(private val link: ObdTransport, private val live: Boolean,
    private val clock: () -> Long,
    private val rejected: (String,String) -> Unit = { _,_ -> },
    private val pause: (Long) -> Unit = { Thread.sleep(it) },
    private val report: (String, Long, Double?) -> Unit) : ObdSource {
    enum class Pid(val command: String, val bytes: Int) {
        SUPPORTED("0100",4), COOLANT("0105",1), SPEED("010D",1), RPM("010C",2), RUNTIME("011F",2), LOAD("0104",1),
        ACTUAL("0162",1), REFERENCE("0163",2), FRICTION("018E",1)
    }

    companion object {
        // 11-bit CAN engine responses only. Require the positive service, matching PID
        // and exact single-frame payload length. Ignore other ECUs, echoes and padding.
        fun decode(pid: Pid, reply: String): Double? {
            val prefix = "7E80" + (2 + pid.bytes) + "41" + pid.command.takeLast(2)
            val values = reply.replace("SEARCHING...", "").lineSequence().mapNotNull { line ->
                val s = line.trim().replace(" ","").uppercase()
                val end = prefix.length + 2*pid.bytes
                if (!s.startsWith(prefix) || s.length !in end..19 || (s.length-end)%2 != 0 ||
                    s.any { it !in "0123456789ABCDEF" }) return@mapNotNull null
                val raw = s.substring(prefix.length,end).toLong(16)
                when (pid) {
                    Pid.COOLANT -> raw - 40.0
                    Pid.RPM -> raw / 4.0
                    Pid.LOAD -> raw * 100.0 / 255
                    Pid.ACTUAL, Pid.FRICTION -> (raw - 125).toDouble().takeIf { raw <= 250L }
                    Pid.REFERENCE -> raw.toDouble().takeIf { raw in 1L..65534L }
                    else -> raw.toDouble()
                }
            }.distinct().toList()
            return values.singleOrNull()
        }
    }

    private var reference: Double? = null
    private var rounds = 0
    private var initialized = false
    private var noData = false
    fun initialize() {
        if (live) pause(3000L)
        val setup = listOf("ATE0","ATL0","ATH1","ATTP6")
        // Clear inherited filters and explicitly select the standard functional CAN address.
        for (cmd in if (live) listOf("ATD") + setup + "ATSH7DF" else setup) {
            val response = link.exchange(cmd,2000)
            if (response.lineSequence().none { it.trim() == "OK" }) throw IOException("Setup failed: $cmd")
        }
        if (live) pause(1000L)
        initialized = true
    }
    var route = "7DF"
        private set
    private fun changeRoute() {
        val next = if (route == "7DF") "7E0" else "7DF"
        val ack = link.exchange("ATSH$next",2000)
        if (ack.lineSequence().none { it.trim() == "OK" }) throw IOException("Setup failed: ATSH$next")
        route = next
    }

    // 0100 is a bitmap, not a signed Int. An RPM reply of zero is valid in ACC.
    fun awaitEngine(progress: (String, Long, Double?) -> Unit): Double? {
        check(initialized)
        val start = clock()
        var attempts = 0
        while (clock()-start < 90000L && attempts < 45) {
            if (attempts++ > 0) changeRoute()
            progress(route, clock()-start, null)
            fun probe(pid: Pid): Double? {
                val left = 90000L - (clock()-start)
                if (left <= 0) return null
                return try { value(pid,minOf(left,2500L)) }
                catch (_: com.aatorque.stats.obd.AdapterTimeoutException) {
                    rejected(pid.command,"Adapter timeout")
                    null
                }
            }
            val bitmap = probe(Pid.SUPPORTED)
            val rpm = probe(Pid.RPM)
            if (bitmap != null || rpm != null) {
                progress(route, clock()-start, rpm)
                return rpm
            }
            val left = 90000L - (clock()-start)
            if (left > 0L) pause(minOf(2000L,left))
        }
        throw IOException("ECU not responding")
    }

    private fun value(pid: Pid, wait: Long = if (rounds == 0 && pid == Pid.SPEED) 9000L else 1800L): Double? {
        val start = clock()
        val reply = link.exchange(pid.command,wait)
        noData = reply.trim().equals("NO DATA",true)
        val result = decode(pid,reply)
        if (live && rounds <= 1 && result == null)
            rejected(pid.command,reply.take(96).replace('\r',' ').replace('\n',' '))
        report(pid.command,clock()-start,result)
        return result
    }
    private fun first(pid: Pid): Double? {
        val start = clock()
        var answer = value(pid)
        if (!live || !initialized || rounds != 0) return answer
        for (attempt in 1..5) {
            if (answer != null || !noData || clock()-start >= 12000L) break
            pause(2000L)
            if (clock()-start > 12000L) break
            changeRoute()
            answer = value(pid)
        }
        return answer
    }

    fun parkedCoolantC(): Double = first(Pid.COOLANT) ?: throw IOException("No coolant reply")

    override fun read(): ObdFrame {
        val speed = first(Pid.SPEED)
        if (live && initialized && speed == null && noData) throw IOException("No ECU speed reply")
        if (live && speed != 0.0) throw IOException(if (speed == null) "Speed unavailable" else "Vehicle moving")
        if (rounds++ % 10 == 0 && reference == null) reference = value(Pid.REFERENCE)
        val start = clock()
        val rpm = value(Pid.RPM)
        val actual = value(Pid.ACTUAL)
        val friction = value(Pid.FRICTION)
        val ref = reference
        val torque = if (rpm != null && rpm in 301.0..7000.0 && actual != null &&
            friction != null && ref != null && clock()-start <= 500L)
                (actual-friction) * ref * 0.737562 / 100 else null
        return ObdFrame(rpm,speed,value(Pid.RUNTIME),value(Pid.LOAD),torque,
            if (torque != null && rpm != null) torque*rpm/5252 else null)
    }
}

/** Deterministic adapter for the same request pipeline as RFCOMM. */
internal class OfflineElm : ObdTransport {
    override val name = "Simulator"
    private var cycle = 0
    override fun open() { cycle = 0 }
    override fun close() {}
    override fun exchange(command: String, timeoutMs: Long): String {
        val bytes = when(command) {
            "ATE0","ATL0","ATH1","ATTP6" -> return "OK\r"
            "0100" -> "BE3FA813"
            "0105" -> "5A"
            "010D" -> { cycle++; "00" }
            "010C" -> ((650 + (cycle % 12)*125)*4).toString(16).padStart(4,'0')
            "011F" -> (120+cycle).toString(16).padStart(4,'0')
            "0104" -> "48"
            "0162" -> "A5"
            "0163" -> "0210"
            "018E" -> "87"
            else -> throw IOException("Unexpected command")
        }
        return "7E8 0${2+bytes.length/2} 41 ${command.takeLast(2)} $bytes\r"
    }
}
