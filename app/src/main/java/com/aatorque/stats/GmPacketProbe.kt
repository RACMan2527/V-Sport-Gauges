package com.aatorque.stats

import com.aatorque.stats.obd.GmRoute
import java.io.IOException

/** Shared live and diagnostic Mode 22 requests. The route is a measured capability,
 * not a consequence of payload length. The full timed call includes any restoration. */
internal data class GmPacketProbe(
    val title: String, val module: GmRoute, val fields: List<EscaladeCandidates.Candidate>,
    val mode: Route = if (1 + fields.sumOf { 2 + it.width } > 7) Route.DEDICATED else Route.AUTO
) {
    enum class Route { AUTO, PHYSICAL, DEDICATED }
    val routeLabel get() = when(mode) { Route.AUTO -> "Auto"; Route.PHYSICAL -> "Physical"; Route.DEDICATED -> "ECM" }

    val command = "22" + fields.joinToString("") { it.request.drop(2) }
    val length = 1 + fields.sumOf { 2 + it.width }
    val routed get() = mode == Route.DEDICATED
    // Diagnostic/profile identifiers are deliberately NOT adapter commands.
    val key get() = when {
        length <= 7 || routed -> command
        mode == Route.AUTO -> command + "-AUTO"
        else -> command + "-PHYS"
    }
    data class Reply(val values: List<Double>?, val reason: String, val wireMs: Long? = null,
                     val frames: Int = 0, val raw: String = "")

    fun measure(clock: () -> Long, exchange: (String) -> String): Reply {
        var wire: Long? = null
        fun send(cmd: String): String {
            if (cmd != command) return exchange(cmd)
            val start = clock()
            return exchange(cmd).also { wire = clock() - start }
        }
        val raw = try {
            when(mode) {
                Route.AUTO -> send(command)
                Route.PHYSICAL -> module.readPhysical(7,command,::send)
                Route.DEDICATED -> module.read(7,command,::send)
            }
        } catch (e: GmRoute.RestoreException) {
            // A failed ECM restore must use the existing ECM reconnect path.
            throw GmAcquisition.FuelRouteRestoreException(e)
        } catch (_: com.aatorque.stats.obd.AdapterTimeoutException) {
            // A restore failure takes precedence above. An isolated setup timeout
            // with a successful restore is a failed probe, not a lost session.
            return Reply(null,"Setup timeout")
        } catch (e: IOException) {
            if (e.message?.startsWith("Adapter rejected ") == true)
                return Reply(null,"Setup rejected")
            throw e
        }
        return decode(raw).copy(wireMs=wire,raw=raw.take(160).replace('\r',' ').replace('\n',' '))
    }

    fun decode(raw: String): Reply {
        val expected = if (routed) module.reply else "18DAF1" + module.reply.takeLast(2)
        return CanEnvelope.decode(raw,expected,length,routed,"22") { payload,frames ->
            decodeFields(payload,frames)
        }
    }

    private fun decodeFields(payload:String,frames:Int):Reply {
        fun fail(reason:String)=Reply(null,reason)
        if (!payload.startsWith("62")) return fail("Bad service")
        val values=mutableListOf<Double>()
        var pos=2
        for (field in fields) {
            if (!payload.startsWith(field.request.drop(2),pos)) return fail("DID mismatch")
            pos+=4
            val bytes=IntArray(field.width) { i -> payload.substring(pos+i*2,pos+i*2+2).toInt(16) }
            pos+=field.width*2
            if (field.width==1 && bytes[0]==255) return fail("Invalid data")
            val value=field.formula.evaluate(bytes)?.takeIf { it in field.min..field.max }
                ?: return fail("Out of range")
            if (field.request=="22005E" && NativeFuelRate.direct(value,0L,NativeFuelRate.Source.DIRECT_22005E)==null) return fail("Invalid fuel")
            values.add(value)
        }
        return Reply(values,"OK",frames=frames)
    }

    companion object {
        data class Group(val title: String, val module: GmRoute, val ids: List<String>) {
            val command = "22" + ids.joinToString("") { it.drop(2) }
        }
        val groups = listOf(
            Group("GM oil",GmRoute.ENGINE,listOf("221C1B","221154")),
            Group("GM trans",GmRoute.TRANSMISSION,listOf("22199A","221940")),
            Group("GM oil + flow",GmRoute.ENGINE,listOf("221C1B","221154","22005E"))
        )
        fun available(catalog: EscaladeCandidates, allowEcm: Boolean): List<GmPacketProbe> {
            val fields=catalog.entries.filter { it.route==null || it.request == "22005E"
                && it.route==GmRoute.ENGINE }.associateBy { it.request }
            return groups.mapNotNull { group ->
                val selected=group.ids.map { fields[it] ?: return@mapNotNull null }
                GmPacketProbe(group.title,group.module,selected).takeIf { !it.routed || allowEcm }
            }
        }
    }
}

/** Reassemble one bounded transaction from the qualified responder only. */
internal object CanEnvelope {
    fun decode(raw:String,expected:String,length:Int,routed:Boolean,service:String,
               parse:(String,Int)->GmPacketProbe.Reply):GmPacketProbe.Reply {
        fun fail(reason: String) = GmPacketProbe.Reply(null,reason)
        if (raw.length > 512) return fail("Oversize")
        val normalized = raw.uppercase().trim()
        if (normalized in setOf("NO DATA","TIMEOUT","STOPPED","CAN ERROR","?",""))
            return fail(normalized.ifBlank { "Empty" })
        val frames = normalized.split(Regex("[\\r\\n]+| +(?=(?:18DAF1|142AF1)[0-9A-F]{2})"))
            .map { it.replace(" ","") }.filter { it.isNotEmpty() }
        if (frames.isEmpty() || frames.size>8) return fail("Frame count")
        val data = mutableListOf<String>()
        for (line in frames) {
            if (line.length !in 12..24 || line.length%2!=0 || line.any { it !in "0123456789ABCDEF" })
                return fail("Bad frame")
            val source = line.take(8)
            if (source != expected) {
                // Another module can answer a functional TCM read. Never combine replies.
                if (!routed && source.startsWith("18DAF1")) continue
                return fail("Wrong ECU")
            }
            data.add(line.drop(8))
        }
        val first=data.firstOrNull() ?: return fail("Wrong ECU")
        if (first.startsWith("037F$service") && first.length>=8) return fail("NRC " + first.substring(6,8))
        val payload = if (first[0]=='0') {
            if (data.size!=1 || first.take(2).toInt(16)!=length || length>7 ||
                first.length < 2+length*2) return fail("Partial reply")
            first.substring(2,2+length*2)
        } else {
            // Classic CAN ISO-TP. The adapter sends flow control. Each prompt is a
            // separate transaction, so an incomplete message cannot leak to the next.
            if (first[0]!='1' || first.length!=16 || length<=7 ||
                first.substring(1,4).toInt(16)!=length) return fail("Bad length")
            val body=StringBuilder(first.drop(4))
            for (i in 1 until data.size) {
                val cf=data[i]
                if (body.length>=length*2 || cf.take(2).toInt(16)!=0x20+(i%16))
                    return fail("Bad sequence")
                val count=minOf(14,length*2-body.length)
                if (cf.length<2+count) return fail("Truncated")
                body.append(cf.substring(2,2+count))
            }
            if (body.length!=length*2) return fail("Incomplete")
            body.toString()
        }
        return parse(payload,data.size)
    }
}
