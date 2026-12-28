package com.aatorque.stats

import com.aatorque.stats.obd.ObdTransport
import java.io.IOException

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
            "015E" -> "00C8"
            "0110" -> "03E8"
            "0162" -> "A5"
            "0163" -> "0210"
            "018E" -> "87"
            else -> throw IOException("Unexpected command")
        }
        return "7E8 0${2+bytes.length/2} 41 ${command.takeLast(2)} $bytes\r"
    }
}
