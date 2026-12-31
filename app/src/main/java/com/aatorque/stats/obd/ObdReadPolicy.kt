// Adapted from zakwakian/obd2-reader, MIT. See assets/licenses/obd2-reader.txt.
package com.aatorque.stats.obd

/** Escalade subset of the fork's read-only guard. The transport never normalizes input. */
internal object ReadOnlyGuard {
    private val setup = setOf("ATZ","ATD","ATE0","ATL0","ATS0","ATH0","ATH1","ATAT1",
        "ATI","ATRV","ATPC","ATDP","ATDPN","ATCP14","ATCP18","ATSHDA11F1","ATSHDA18F1",
        "ATSHDA1AF1","ATCRA142AF11A","ATFCSH14DA1AF1",
        "ATSHDA40F1","ATCRA142AF140","ATFCSH14DA40F1","ATSHDB33F1","ATCRA142AF111","ATCRA142AF118","ATCRA","ATFCSM0","ATFCSM1",
        "ATFCSH14DA11F1","ATFCSH14DA18F1","ATFCSD300000")
    private val protocol = Regex("AT(SP[0-9]|TP[1-9])")
    private val standard = Regex("01([0-9A-F]{2}){1,6}1?")
    private val enhanced = Regex("22[0-9A-F]{4}")
    // Exact read-only diagnostic probes. No arbitrary concatenated identifiers.
    private val benchmarkReads = setOf("221C1B1154","22199A1940","221C1B1154005E")
    fun allowed(cmd: String): Boolean = cmd in setup || cmd in benchmarkReads || protocol.matches(cmd) ||
        standard.matches(cmd) || (enhanced.matches(cmd) && cmd != "22207E" && cmd != "2220D0")
    fun checkCommand(cmd: String) = require(allowed(cmd)) { "Rejected adapter command" }
}

/** One connection's standard PID bitmaps. A missing page is unknown. */
internal data class SupportedPages(val pages: Map<Int,Long>) {
    fun advertised(number: Int): Boolean? {
        require(number in 1..255)
        val base = (number-1) / 32 * 32
        val mask = pages[base] ?: return null
        return mask and (1L shl (base+32-number)) != 0L
    }

    companion object {
        private val data = Regex("41[0-9A-F]{10}")
        private val can = Regex("(?:7E[89A-F]|18DAF1[0-9A-F]{2})06(41[0-9A-F]{10})(?:[0-9A-F]{2})?")
        fun bitmap(base: Int, reply: String): Long? {
            val prefix = "41"+base.toString(16).uppercase().padStart(2,'0')
            return reply.lineSequence().mapNotNull {
                val line = it.trim().uppercase().replace(" ","").removePrefix("SEARCHING...")
                val bytes = if (data.matches(line)) line else can.matchEntire(line)?.groupValues?.get(1)
                bytes?.takeIf { it.startsWith(prefix) }?.substring(4)?.toLongOrNull(16)
            }.reduceOrNull { union, value -> union or value }
        }

        fun discover(first: Long?, read: (String) -> String?): SupportedPages {
            val found = linkedMapOf<Int,Long>()
            for (base in 0..0xC0 step 32) {
                val command = "01"+base.toString(16).uppercase().padStart(2,'0')
                val bits = if (base == 0 && first != null) first else bitmap(base,read(command) ?: break) ?: break
                found[base] = bits
                if (bits and 1L == 0L) break
            }
            return SupportedPages(found.toMap())
        }
    }
}

/** Dedicated protocol 7 address changes for a single-frame GM read. Never switch CAN protocols. */
internal enum class GmRoute(val header: String, val reply: String) {
    ENGINE("14DA11F1","142AF111"), TRANSMISSION("14DA18F1","142AF118"),
    CLUSTER("14DA1AF1","142AF11A"), BODY("14DA40F1","142AF140");

    class RestoreException : java.io.IOException("GM route restore failed. Reconnect adapter")

    fun read(protocol: Int, request: String, exchange: (String) -> String): String {
        require(protocol == 7 && request.startsWith("22"))
        ReadOnlyGuard.checkCommand(request)
        val enter = listOf("ATCP14","ATSH"+header.drop(2),"ATCRA"+reply,
            "ATFCSH"+header,"ATFCSD300000","ATFCSM1")
        fun configure(cmd: String) {
            ReadOnlyGuard.checkCommand(cmd)
            if (exchange(cmd).trim() != "OK") throw java.io.IOException("Adapter rejected $cmd")
        }
        try {
            enter.forEach { configure(it) }
            return exchange(request)
        } finally {
            // A failed restore must invalidate the connection before normal polling resumes.
            var failed = false
            for (cmd in listOf("ATFCSM0","ATCRA","ATCP18","ATSHDB33F1")) {
                if (runCatching { configure(cmd) }.isFailure) failed = true
            }
            if (failed) throw RestoreException()
        }
    }

    /** Standard 29-bit physical ECM address at the already-restored priority 18.
     * Keep default automatic flow control/filter. Restore even on a failed setup/read. */
    fun readPhysical(protocol:Int, request:String, exchange:(String)->String):String {
        require(protocol==7 && this==ENGINE && request=="221C1B1154005E")
        ReadOnlyGuard.checkCommand(request)
        fun configure(cmd:String) {
            ReadOnlyGuard.checkCommand(cmd)
            if (exchange(cmd).trim()!="OK") throw java.io.IOException("Adapter rejected $cmd")
        }
        try {
            configure("ATSHDA11F1")
            return exchange(request)
        } finally {
            if (runCatching { configure("ATSHDB33F1") }.isFailure) throw RestoreException()
        }
    }

    fun data(request: String, raw: String, length: Int): IntArray? {
        require(length in 1..4 && request.startsWith("22") && ReadOnlyGuard.allowed(request))
        val prefix = reply+"0"+(length+3)+"62"+request.drop(2)
        val size = prefix.length + length*2
        val body = raw.lineSequence().map { it.trim().uppercase().replace(" ","") }
            .filter { it.startsWith(prefix) && it.length in size..24 && it.length % 2 == 0 &&
                it.all { ch -> ch in "0123456789ABCDEF" } }
            .map { it.substring(prefix.length,size) }.distinct().singleOrNull() ?: return null
        return body.chunked(2).map { it.toInt(16) }.toIntArray()
    }
}
