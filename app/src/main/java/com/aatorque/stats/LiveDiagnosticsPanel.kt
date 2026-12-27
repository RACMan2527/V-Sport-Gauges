package com.aatorque.stats

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.roundToInt

/** A single design coordinate system, fitted into the measured Android Auto
 * viewport. The centered content is 27.5% narrower while retaining its
 * vertical scale and readable font proportions. The real Back control shares
 * the same bounds. No additional PID reads. */
internal class LiveDiagnosticsPanel(context: Context, back: () -> Unit) : FrameLayout(context) {
    data class Data(val ecu: String = "ECU Waiting", val connected: Boolean = false,
        val investigation: Boolean = false, val ignition: IgnitionDiagnostics.Reading = IgnitionDiagnostics.Reading(),
        val rpm: Int? = null, val engine: String = "—", val remote: String = "—",
        val runtime: String = "", val errors: Int? = null,
        val health: PidHealthMonitor.Snapshot = PidHealthMonitor.Snapshot(),
        val reads: Double? = null, val ipcMs: Double? = null, val pollingMs: Long = 100L, val torquePeak: Double? = null,
        val roads: RoadSourceUsage.Snapshot = RoadSourceUsage.Snapshot(), val polling: PollingEffectivenessMonitor.Snapshot = PollingEffectivenessMonitor.Snapshot())
    private var data = Data()
    private val content = Content(context)
    private val backView = TextView(context).apply {
        text = "Back"
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setTypeface(typeface, Typeface.BOLD)
        includeFontPadding = false
        background = QuickControlsTheme.surface(context, QuickControlsTheme.SELECTED, 6)
        isFocusable = true
        setOnClickListener { back() }
    }
    init {
        // The full-viewport host is transparent. Only the centered content is
        // opaque/clickable; the existing Quick Controls scrim owns outside taps.
        content.isClickable = true
        addView(content, LayoutParams(1,1))
        addView(backView, LayoutParams(1,1))
    }
    private fun scale(w: Int,h: Int) = minOf(w/1280f,h/637f).coerceAtLeast(0f)
    override fun onMeasure(widthMeasureSpec: Int,heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val k = scale(w,h)
        val kx = k*WIDTH_FRACTION
        val left = (w-1280*kx)/2
        val top = (h-637*k)/2
        val contentLp = content.layoutParams as LayoutParams
        contentLp.width = (1280*kx).roundToInt().coerceAtLeast(1)
        contentLp.height = (637*k).roundToInt().coerceAtLeast(1)
        contentLp.leftMargin = left.roundToInt()
        contentLp.topMargin = top.roundToInt()
        val lp = backView.layoutParams as LayoutParams
        lp.width = (1240*kx).roundToInt().coerceAtLeast(1)
        lp.height = (32*k).roundToInt().coerceAtLeast(1)
        lp.leftMargin = (left+20*kx).roundToInt()
        lp.topMargin = (top+596*k).roundToInt()
        backView.setTextSize(TypedValue.COMPLEX_UNIT_PX,21*k)
        super.onMeasure(widthMeasureSpec,heightMeasureSpec)
    }
    fun update(value: Data) {
        data = value
        val h = value.health
        content.contentDescription = "Live diagnostics. ${value.ecu}. Engine Run Time: ${value.runtime}. " +
            "Engine ${value.engine}. RPM ${value.rpm ?: "unknown"}. Power mode ${value.ignition.mode}. " +
            "Ignition input ${value.ignition.input}. Remote start ${value.remote}. Adapter errors: ${value.errors ?: "unknown"}. Active PIDs: ${h.active}. " +
            "V-Sport Reads: ${number(value.reads)} PID/s. Torque Peak Rate: ${number(value.torquePeak)} PID/s. " +
            "Responding: ${h.responding} of ${h.active}. Faults: ${h.faults}. Configured polling: ${value.pollingMs} ms. Average value IPC: ${ms(value.ipcMs)}. " +
            "Polling effectiveness: ${timingLabel(value.polling.timing)}. ${pollingLabel(value.polling)}. " +
            "Actual average request interval: ${ms(value.polling.actualMs)}. Recommended polling: ${value.polling.recommendedMs?.let { "$it ms" } ?: "—"}. " +
            "Observed timing reference source interval: ${ms(value.polling.observedSourceMs)}. Road data: sources agree ${value.roads.agreed}, OSM used ${value.roads.osm}, state database used ${value.roads.state}, assumed ${value.roads.assumed}. Agreement share ${percent(value.roads.agreementPercent)}."
        content.invalidate()
    }
    private fun number(x: Double?) = x?.takeIf { it.isFinite() }?.let { String.format(Locale.US,"%.1f",it) } ?: "—"
    private fun ms(x: Double?) = x?.takeIf { it.isFinite() }?.let { number(it)+" ms" } ?: "—"
    private fun percent(x: Double?) = when {
        x == null || !x.isFinite() -> "—"
        x > 0 && x < 0.1 -> "<0.1%"
        else -> number(x)+"%"
    }
    private fun pollingModeLabel(s: PollingEffectivenessMonitor.Snapshot) = when (s.mode) {
        PollingEffectivenessMonitor.Mode.LEARNING -> if (s.testedSettings == 1) "Learning · 1 setting" else "Learning"
        PollingEffectivenessMonitor.Mode.OPTIMAL -> "Optimal"
        PollingEffectivenessMonitor.Mode.TOO_FAST -> "Too fast"
        PollingEffectivenessMonitor.Mode.TOO_SLOW -> "Too slow"
    }
    private fun pollingLabel(s: PollingEffectivenessMonitor.Snapshot): String =
        pollingModeLabel(s) + (s.capturePercent?.let { " · ${percent(it)} capture" } ?: "")
    private fun timingLabel(t: PollingTimingBalance?): String = when {
        t == null -> "Awaiting timing"
        t.headroomMs < -0.05 -> "${ms(-t.headroomMs)} over source"
        else -> "${ms(t.headroomMs.coerceAtLeast(0.0))} headroom"
    }
    private fun pollingColor(mode: PollingEffectivenessMonitor.Mode) = when (mode) {
        PollingEffectivenessMonitor.Mode.LEARNING -> MUTED
        PollingEffectivenessMonitor.Mode.OPTIMAL -> GREEN
        PollingEffectivenessMonitor.Mode.TOO_FAST -> ICE
        PollingEffectivenessMonitor.Mode.TOO_SLOW -> YELLOW
    }
    private fun alarmColor(mode: PidHealthMode) = when (mode) {
        PidHealthMode.HIDDEN -> GREEN
        PidHealthMode.BLUE -> ICE
        PidHealthMode.YELLOW -> YELLOW
        PidHealthMode.RED -> RED
    }
    private inner class Content(context: Context) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private fun rect(c: Canvas,x: Float,y: Float,w: Float,h: Float,color: Int,r: Float=0f) {
            if (w <= 0 || h <= 0) return
            p.color=color; p.style=Paint.Style.FILL
            c.drawRoundRect(x,y,x+w,y+h,r/WIDTH_FRACTION,r,p)
        }
        private fun text(c: Canvas,s: String,x: Float,y: Float,size: Float,color: Int=Color.WHITE,
                         align: Paint.Align=Paint.Align.LEFT,bold: Boolean=false,max: Float=Float.MAX_VALUE) {
            p.color=color; p.style=Paint.Style.FILL; p.textAlign=align
            p.typeface=if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            // Counteract the layout's horizontal compression for text only.
            // measureText includes this scale so existing width limits still fit.
            p.textScaleX=1f/WIDTH_FRACTION
            p.textSize=size
            val w=p.measureText(s)
            if (w>max && w>0) p.textSize=size*max/w
            c.drawText(s,x,y,p)
        }
        private fun bar(c: Canvas,x: Float,y: Float,w: Float,h: Float,value: Double?,color: Int) {
            rect(c,x,y,w,h,TRACK,4f)
            val fraction=(value?.takeIf { it.isFinite() } ?: 0.0).coerceIn(0.0,100.0)/100.0
            rect(c,x,y,(w*fraction).toFloat(),h,color,4f)
        }
        private fun timingBar(c: Canvas,x: Float,y: Float,w: Float,h: Float,t: PollingTimingBalance?) {
            rect(c,x,y,w,h,TRACK,4f)
            if (t == null) return
            val path = android.graphics.Path().apply {
                addRoundRect(RectF(x,y,x+w,y+h),4f/WIDTH_FRACTION,4f,android.graphics.Path.Direction.CW)
            }
            val saved = c.save()
            c.clipPath(path)
            val overlap = (w * t.overlapPercent / 100.0).toFloat()
            rect(c,x,y,w,h,if(t.headroomMs < 0.0) YELLOW else GREEN)
            rect(c,x,y,overlap,h,ICE)
            c.restoreToCount(saved)
        }
        private fun roadBar(c: Canvas,x: Float,y: Float,w: Float,h: Float,usage: RoadSourceUsage.Snapshot) {
            rect(c,x,y,w,h,TRACK,4f)
            if (usage.total == 0L) return
            // Clip the segments to one continuous rounded track, so no unfilled seams.
            val path = android.graphics.Path().apply {
                addRoundRect(RectF(x,y,x+w,y+h),4f/WIDTH_FRACTION,4f,android.graphics.Path.Direction.CW)
            }
            val saved = c.save()
            c.clipPath(path)
            var previous = x
            var cumulative = 0L
            val colors = listOf(RoadSourcePalette.AGREED,RoadSourcePalette.OSM,RoadSourcePalette.STATE,RoadSourcePalette.ASSUMED)
            usage.counts.forEachIndexed { index, count ->
                cumulative += count
                val next = x + (w * (cumulative.toDouble() / usage.total)).toFloat()
                if (next > previous) rect(c,previous,y,next-previous,h,colors[index])
                previous = next
            }
            c.restoreToCount(saved)
        }
        override fun onDraw(c: Canvas) {
            super.onDraw(c)
            // Content is already measured to the compressed panel bounds.
            val k=minOf(width/(1280f*WIDTH_FRACTION),height/637f)
            if (k<=0f) return
            c.save()
            val kx=k*WIDTH_FRACTION
            c.translate((width-1280*kx)/2,(height-637*k)/2)
            c.scale(kx,k)
            val d=data; val h=d.health; val right=Paint.Align.RIGHT; val center=Paint.Align.CENTER
            rect(c,0f,0f,1280f,637f,BG,8f)
            if (d.investigation) {
                text(c,"GM PID INVESTIGATION",640f,45f,30f,ICE,center,true)
                text(c,d.ecu+"   ·   "+d.engine+"   ·   Remote start "+d.remote,640f,103f,25f,align=center,max=1190f)
                listOf("Power mode   22207E   7E0","Ignition input   2220D0   7E0",
                    "Power mode   22207E   Auto","Ignition input   2220D0   Auto").forEachIndexed { i,label ->
                    val y=140f+i*85f
                    rect(c,30f,y,1220f,74f,BOX,7f)
                    text(c,label,55f,y+46f,25f,max=640f)
                    text(c,d.ignition.rows.getOrNull(i) ?: "—",1220f,y+46f,24f,ICE,right,max=510f)
                }
                text(c,"Torque imports   ·   Raw byte and sample time   ·   Auto = blank header",640f,528f,21f,MUTED,center,max=1180f)
                c.restore()
                return
            }
            text(c,"LIVE DIAGNOSTICS",640f,30f,25f,ICE,center,true)
            rect(c,20f,37f,1240f,1.5f,ICE)
            rect(c,20f,42f,1240f,54f,BOX,7f)
            p.color=if(d.connected) GREEN else YELLOW
            val dotRadiusX=6f/WIDTH_FRACTION
            c.drawOval(40f-dotRadiusX,50f,40f+dotRadiusX,62f,p)
            text(c,d.ecu,57f,63f,21f,max=298f)
            text(c,d.engine,481f,63f,21f,align=center,max=218f)
            text(c,(d.rpm?.toString() ?: "—")+" RPM",792f,63f,21f,align=center,max=245f)
            text(c,"Runtime "+d.runtime.ifBlank { "—" },1240f,63f,21f,align=right,max=308f)
            text(c,"Power mode "+d.ignition.mode,38f,88f,20f,ICE,max=300f)
            text(c,"Ignition input "+d.ignition.input,481f,88f,20f,ICE,center,max=265f)
            text(c,"Remote start "+d.remote,822f,88f,20f,ICE,center,max=390f)
            text(c,"Errors "+(d.errors?.toString() ?: "—"),1240f,88f,20f,
                if ((d.errors ?: 0)>0) YELLOW else MUTED,right,max=208f)
            rect(c,20f,101f,1240f,136f,BOX,8f)
            text(c,"DATA STREAM",38f,129f,20f,ICE,bold=true)
            val metrics=listOf(Triple("Active PIDs",if(d.connected) h.active.toString() else "—",""),
                Triple("V-Sport Reads",number(d.reads),"PID/s"),
                Triple("Torque Peak Rate",number(d.torquePeak),"PID/s"))
            metrics.forEachIndexed { i,m ->
                val x=140f+i*205f
                text(c,m.first,x,162f,20f,MUTED,center,max=190f)
                text(c,m.second,x,198f,32f,Color.WHITE,center,true,max=190f)
                text(c,m.third,x,220f,17f,MUTED,center)
            }
            rect(c,660f,140f,1f,79f,TRACK)
            text(c,"PID RESPONSE STATUS",685f,155f,21f,ICE,bold=true)
            text(c,if(d.connected) "${h.responding} / ${h.active}" else "—",1238f,155f,30f,
                if(!d.connected) MUTED else alarmColor(h.mode),right,true)
            text(c,"Avg Torque IPC",685f,190f,22f)
            text(c,ms(d.ipcMs),1238f,190f,26f,Color.WHITE,right,true)
            text(c,"Configured polling",685f,220f,22f)
            text(c,"${d.pollingMs} ms",1238f,220f,26f,Color.WHITE,right,true)
            rect(c,20f,248f,1240f,86f,BOX,6f)
            text(c,"POLLING EFFECTIVENESS",38f,273f,20f,ICE,bold=true,max=410f)
            val polling = d.polling
            val pc = pollingColor(polling.mode)
            text(c,pollingLabel(polling),895f,273f,23f,pc,right,max=430f)
            val timing = polling.timing
            text(c,timingLabel(timing),1238f,273f,25f,if(timing==null) MUTED else ICE,right,true,max=332f)
            timingBar(c,38f,281f,1200f,11f,timing)
            val timings = listOf("Set: ${d.pollingMs} ms", "Actual avg: ${ms(polling.actualMs)}",
                "Recommended: ${polling.recommendedMs?.let { "$it ms" } ?: "—"}",
                "Source avg: ${ms(polling.observedSourceMs)}")
            timings.forEachIndexed { i, label ->
                text(c,label,38f+i*303f,319f,23f,if(i==2 && polling.recommendedMs!=null) pc else Color.WHITE,max=291f)
            }
            rect(c,20f,345f,1240f,191f,BOX,8f)
            text(c,"PID HEALTH",38f,371f,20f,ICE,bold=true)
            rect(c,660f,381f,1f,140f,TRACK)
            val statuses = listOf(
                Triple("Responding",PidHealthEvidence.Status.RESPONDING,GREEN),
                Triple("Awaiting data",PidHealthEvidence.Status.WAITING,MUTED),
                Triple("Source stopped",PidHealthEvidence.Status.SOURCE_STOPPED,YELLOW),
                Triple("Invalid",PidHealthEvidence.Status.INVALID,RED),
                Triple("Missing",PidHealthEvidence.Status.MISSING,RED),
                Triple("Unresponsive",PidHealthEvidence.Status.UNRESPONSIVE,RED))
            statuses.forEachIndexed { i,m ->
                val x = if(i<3) 38f else 685f
                val rx = if(i<3) 635f else 1238f
                val y = 395f+(i%3)*49f
                text(c,m.first,x,y,23f)
                val count=h.count(m.second)
                val share=pidHealthPercent(d.connected,count,h.active)
                text(c,if(d.connected) "$count · ${percent(share)}" else "—",rx,y,25f,
                    if(count==0) MUTED else m.third,right,true,max=235f)
                bar(c,x,y+8f,rx-x,9f,share,m.third)
            }
            rect(c,20f,546f,1240f,39f,BOX,6f)
            text(c,"ROAD DATA",38f,572f,20f,ICE,bold=true,max=175f)
            roadBar(c,225f,558f,900f,15f,d.roads)
            text(c,percent(d.roads.agreementPercent),1238f,573f,24f,
                if (d.roads.total > 0) RoadSourcePalette.AGREED else MUTED,right,max=105f)
            c.restore()
        }
    }
    companion object {
        private const val WIDTH_FRACTION=0.725f
        private val BG=Color.rgb(9,13,18)
        private val BOX=Color.rgb(32,47,63)
        private val TRACK=Color.rgb(64,86,108)
        private val ICE=QuickControlsTheme.ICE
        private val BLUE=Color.rgb(87,148,208)
        private val GREEN=Color.rgb(83,220,143)
        private val YELLOW=Color.rgb(255,204,80)
        private val RED=Color.rgb(239,102,102)
        private val MUTED=Color.rgb(184,202,221)
    }
}
