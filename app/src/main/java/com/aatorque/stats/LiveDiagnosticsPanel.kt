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
        val rpm: Int? = null, val engine: String = "—", val remote: String = "—",
        val runtime: String = "", val errors: Int? = null,
        val health: PidHealthMonitor.Snapshot = PidHealthMonitor.Snapshot(),
        val reads: Double? = null, val ipcMs: Double? = null, val pollingMs: Long = 100L, val sourcePeakRate: Double? = null,
        val roads: RoadSourceUsage.Snapshot = RoadSourceUsage.Snapshot(), val polling: PollingEffectivenessMonitor.Snapshot = PollingEffectivenessMonitor.Snapshot(),
        val fuelRate: AcquisitionStatus.Flow? = null)
    private var data = Data()
    private var ignitionLabel = ""
    private var engineLabel = "—"
    private var history = SessionDeliveryHistory.Snapshot()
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
    private fun scale(w: Int,h: Int) = minOf(w/(1280f*WIDTH_FRACTION),h/DESIGN_HEIGHT).coerceAtLeast(0f)
    override fun onMeasure(widthMeasureSpec: Int,heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val k = scale(w,h)
        val kx = k*WIDTH_FRACTION
        val left = (w-1280*kx)/2
        val top = (h-DESIGN_HEIGHT*k)/2
        val contentLp = content.layoutParams as LayoutParams
        contentLp.width = (1280*kx).roundToInt().coerceAtLeast(1)
        contentLp.height = (DESIGN_HEIGHT*k).roundToInt().coerceAtLeast(1)
        contentLp.leftMargin = left.roundToInt()
        contentLp.topMargin = top.roundToInt()
        val lp = backView.layoutParams as LayoutParams
        lp.width = (1240*kx).roundToInt().coerceAtLeast(1)
        lp.height = (32*k).roundToInt().coerceAtLeast(1)
        lp.leftMargin = (left+20*kx).roundToInt()
        lp.topMargin = (top+494*k).roundToInt()
        backView.setTextSize(TypedValue.COMPLEX_UNIT_PX,21*k)
        super.onMeasure(widthMeasureSpec,heightMeasureSpec)
    }
    fun update(value: Data) {
        data = value
        val now = android.os.SystemClock.elapsedRealtime()
        val ignition = AcquisitionStatus.ignition(value.connected, now)
        engineLabel = if (value.connected) SourceIgnition.displayState(NativeFeed.freshIgnition(now),EngineState.state(now)) ?: value.engine else value.engine
        history = SessionDeliveryHistory.process.snapshot()
        ignitionLabel = "Ignition 22F085  $ignition"
        val h = value.health
        content.contentDescription = "Live diagnostics. ${value.ecu}. Engine Run Time: ${value.runtime}. " +
            "Engine $engineLabel. RPM ${value.rpm ?: "unknown"}. " +
            "Fuel flow: ${fuelNumber(value.fuelRate?.gallonsPerHour)} US gallons per hour, ${fuelNumber(value.fuelRate?.litersPerHour)} liters per hour. ${fuelSource(value)}. " +
            "ECU current ${fuelNumber(value.fuelRate?.ecuCurrent)}, session average ${fuelNumber(value.fuelRate?.ecuAverage)} US gal/h. " +
            "MAF current ${fuelNumber(value.fuelRate?.mafCurrent)}, session average ${fuelNumber(value.fuelRate?.mafAverage)} US gal/h. " +
            "$ignitionLabel. Remote start ${value.remote}. Adapter errors: ${value.errors ?: "unknown"}. Active PIDs: ${h.active}. " +
            "V-Sport Reads: ${number(value.reads)} PID/s. ${AcquisitionStatus.peakDescription}: ${number(value.sourcePeakRate)} PID/s. " +
            "Responding: ${h.responding} of ${h.active}. Faults: ${h.faults}. Session faults ${history.faults}, resolved ${history.recovered}, recovery attempts ${history.recoveryAttempts}. Configured polling: ${value.pollingMs} ms. ${AcquisitionStatus.responseDescription}: ${ms(value.ipcMs)}. " +
            "Polling effectiveness: ${timingLabel(value.polling.timing)}. ${pollingLabel(value.polling)}. " +
            "Actual average request interval: ${ms(value.polling.actualMs)}. Recommended polling: ${recommendation(value.polling)}. " +
            "Observed timing reference source interval: ${ms(value.polling.observedSourceMs)}. Road data: sources agree ${value.roads.agreed}, OSM used ${value.roads.osm}, state database used ${value.roads.state}, assumed ${value.roads.assumed}. Agreement share ${percent(value.roads.agreementPercent)}."
        content.invalidate()
    }
    private fun number(x: Double?) = x?.takeIf { it.isFinite() }?.let { String.format(Locale.US,"%.1f",it) } ?: "—"
    private fun fuelNumber(x: Double?) = x?.takeIf { it.isFinite() }?.let {
        String.format(Locale.US,"%.2f",it)
    } ?: "—"
    private fun fuelSource(d: Data) = d.fuelRate?.sourceLabel ?:
        AcquisitionStatus.noFuel
    private fun ms(x: Double?) = x?.takeIf { it.isFinite() }?.let { number(it)+" ms" } ?: "—"
    private fun percent(x: Double?) = when {
        x == null || !x.isFinite() -> "—"
        x > 0 && x < 0.1 -> "<0.1%"
        else -> number(x)+"%"
    }
    private fun recommendation(s: PollingEffectivenessMonitor.Snapshot) =
        s.recommendedMs?.let { "$it ms" + if (s.recommendationPrior) " (prior)" else "" } ?: "—"
    private fun pollingModeLabel(s: PollingEffectivenessMonitor.Snapshot) = when (s.mode) {
        PollingEffectivenessMonitor.Mode.LEARNING -> if (s.testedSettings == 1 && s.actualMs != null) "1 setting measured" else "Learning"
        PollingEffectivenessMonitor.Mode.OPTIMAL -> "Good capture"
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
        private fun icon(c: Canvas,x: Float,y: Float,type: Int,color: Int=ICE) {
            // The panel is horizontally compressed for the AA viewport. Keep every
            // icon geometrically square by compensating only the icon canvas.
            val saved = c.save()
            c.scale(1f/WIDTH_FRACTION,1f,x,y)
            p.color=color; p.style=Paint.Style.STROKE; p.strokeWidth=2.5f
            when (type) {
                0 -> { c.drawCircle(x,y,11f,p); c.drawLine(x-16,y,x-7,y,p); c.drawLine(x+7,y,x+16,y,p) }
                1 -> { c.drawRect(x-12,y-9,x+12,y+9,p); c.drawLine(x-17,y-5,x-12,y-5,p); c.drawLine(x+12,y+5,x+17,y+5,p) }
                2 -> { c.drawCircle(x,y,11f,p); c.drawLine(x,y-7,x,y+5,p); c.drawLine(x,y+5,x+6,y+9,p) }
                else -> { c.drawLine(x-12,y,x-4,y,p); c.drawLine(x-4,y,x+2,y-8,p); c.drawLine(x+2,y-8,x+12,y+7,p) }
            }
            p.style=Paint.Style.FILL
            c.restoreToCount(saved)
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
            val k=minOf(width/(1280f*WIDTH_FRACTION),height/DESIGN_HEIGHT)
            if (k<=0f) return
            c.save()
            val kx=k*WIDTH_FRACTION
            c.translate((width-1280*kx)/2,(height-DESIGN_HEIGHT*k)/2)
            c.scale(kx,k)
            val d=data; val h=d.health; val right=Paint.Align.RIGHT; val center=Paint.Align.CENTER
            rect(c,0f,0f,1280f,DESIGN_HEIGHT,BG,8f)
            text(c,"LIVE DIAGNOSTICS · "+AcquisitionStatus.name.uppercase(Locale.US),640f,30f,25f,ICE,center,true)
            rect(c,20f,37f,1240f,1.5f,ICE)
            rect(c,20f,84f,1240f,54f,BOX,7f)
            p.color=if(d.connected) GREEN else YELLOW
            val dotRadiusX=6f/WIDTH_FRACTION
            c.drawOval(40f-dotRadiusX,92f,40f+dotRadiusX,104f,p)
            text(c,d.ecu,57f,105f,21f,max=298f)
            rect(c,330f,91f,174f,38f,AcquisitionStatus.badgeBackground,6f)
            icon(c,348f,110f,2,AcquisitionStatus.badgeForeground)
            text(c,AcquisitionStatus.name,372f,118f,21f,Color.WHITE,bold=true,max=120f)
            text(c,engineLabel,650f,105f,21f,align=center,max=180f)
            text(c,(d.rpm?.toString() ?: "—")+" RPM",860f,105f,21f,align=center,max=180f)
            text(c,"Runtime "+d.runtime.ifBlank { "—" },1240f,105f,21f,align=right,max=308f)
            text(c,"Remote start "+d.remote,38f,130f,20f,ICE,max=460f)
            text(c,ignitionLabel,768f,130f,19f,ICE,center,max=500f)
            text(c,"Errors "+(d.errors?.toString() ?: "—"),1240f,130f,20f,
                if ((d.errors ?: 0)>0) YELLOW else MUTED,right,max=208f)
            val metrics=listOf(Triple("Active PIDs",if(d.connected) h.active.toString() else "—",""),
                Triple(AcquisitionStatus.readsLabel,number(d.reads),"PID/s"),
                Triple(AcquisitionStatus.peakLabel,number(d.sourcePeakRate),"PID/s"))
            metrics.forEachIndexed { i,m ->
                val x=20f+i*420f
                rect(c,x,146f,400f,78f,BOX,8f)
                icon(c,x+30f,169f,if(i==0) 1 else if(i==1) 3 else 2)
                text(c,m.first,x+54f,172f,17f,MUTED,bold=true,max=300f)
                text(c,m.second,x+54f,206f,28f,if(d.connected) GREEN else MUTED,bold=true,max=300f)
                text(c,m.third,x+54f,219f,14f,MUTED)
            }
            val responseX=20f
            rect(c,responseX,232f,610f,116f,BOX,8f)
            icon(c,responseX+32f,255f,3)
            text(c,"PID RESPONSE",responseX+58f,261f,19f,ICE,bold=true)
            val responsePct=if(h.active>0) h.responding*100.0/h.active else 0.0
            bar(c,responseX+25f,271f,560f,10f,responsePct,GREEN)
            text(c,"Responding",responseX+35f,299f,16f,MUTED)
            text(c,if(d.connected) "${h.responding} / ${h.active}" else "—",responseX+35f,330f,25f,if(h.responding==h.active && h.active>0) GREEN else MUTED,bold=true)
            text(c,"Faults",responseX+255f,299f,16f,MUTED)
            text(c,h.faults.toString(),responseX+255f,330f,25f,if(h.faults==0) GREEN else RED,bold=true)
            text(c,AcquisitionStatus.responseLabel,responseX+390f,299f,16f,MUTED,max=190f)
            text(c,ms(d.ipcMs),responseX+390f,330f,22f,Color.WHITE,bold=true,max=190f)

            val fuelX=650f
            rect(c,fuelX,232f,610f,116f,BOX,8f)
            icon(c,fuelX+32f,255f,3)
            text(c,"FUEL FLOW",fuelX+58f,260f,19f,ICE,bold=true)
            val flow=d.fuelRate
            if (AcquisitionStatus.direct) {
                val effective = if (flow?.gallonsPerHour != null)
                    "${fuelSource(d)} ${fuelNumber(flow.gallonsPerHour)} gal/h · ${fuelNumber(flow.litersPerHour)} L/h"
                    else fuelSource(d)
                text(c,effective,fuelX+575f,260f,17f,
                    if(flow?.gallonsPerHour != null) ICE else MUTED,right,max=335f)
                text(c,"US gal/h",fuelX+35f,281f,16f,MUTED)
                text(c,"Current",fuelX+390f,281f,16f,MUTED,right)
                text(c,"Session avg",fuelX+575f,281f,16f,MUTED,right)
                rect(c,fuelX+25f,287f,560f,1f,TRACK)
                fun method(label: String, current: Double?, average: Double?, y: Float) {
                    text(c,label,fuelX+35f,y,17f,Color.WHITE)
                    text(c,fuelNumber(current),fuelX+390f,y,21f,if(current != null) Color.WHITE else MUTED,right,bold=true)
                    text(c,fuelNumber(average),fuelX+575f,y,21f,if(average != null) Color.WHITE else MUTED,right,bold=true)
                }
                method(if (NativeSource.protocol == 7) "ECU · 22005E" else "ECU · 015E",flow?.ecuCurrent,flow?.ecuAverage,309f)
                method("MAF · 0110",flow?.mafCurrent,flow?.mafAverage,335f)
            } else {
                text(c,fuelSource(d),fuelX+575f,260f,17f,MUTED,right,max=320f)
                text(c,"US gal/h",fuelX+35f,297f,16f,MUTED)
                text(c,"L/h",fuelX+325f,297f,16f,MUTED)
                text(c,"—",fuelX+35f,330f,27f,MUTED,bold=true,max=245f)
                text(c,"—",fuelX+325f,330f,27f,MUTED,bold=true,max=245f)
            }

            val polling=d.polling
            val pc=pollingColor(polling.mode)
            rect(c,20f,356f,610f,92f,BOX,8f)
            icon(c,52f,379f,2)
            text(c,"POLLING EFFECTIVENESS",78f,385f,17f,ICE,bold=true,max=300f)
            text(c,pollingLabel(polling),600f,385f,16f,pc,right,max=250f)
            timingBar(c,38f,396f,555f,9f,polling.timing)
            text(c,"Set ${d.pollingMs} ms",38f,425f,15f,Color.WHITE)
            if (AcquisitionStatus.direct) {
                text(c,"Poll ${ms(polling.actualMs)}",170f,425f,15f,Color.WHITE,max=135f)
                text(c,"PID ${ms(polling.observedSourceMs)}",315f,425f,15f,Color.WHITE,max=135f)
                text(c,"Batch ${ms(NativeSource.batchCycleMs?.toDouble())}",455f,425f,15f,Color.WHITE,max=140f)
            } else {
                text(c,"Poll ${ms(polling.actualMs)}",230f,425f,15f,Color.WHITE,max=170f)
                text(c,"PID ${ms(polling.observedSourceMs)}",430f,425f,15f,Color.WHITE,max=165f)
            }
            text(c,timingLabel(polling.timing),38f,442f,16f,if(polling.timing==null) MUTED else ICE)
            text(c,"Recommended ${recommendation(polling)}",600f,442f,16f,pc,right,max=295f)

            rect(c,650f,356f,610f,92f,BOX,8f)
            icon(c,682f,379f,0)
            text(c,"PID HEALTH",708f,385f,17f,ICE,bold=true)
            text(c,"Session F/R ${history.faults}/${history.recovered}",995f,385f,15f,MUTED,center,max=235f)
            text(c,if(d.connected) "${h.responding} / ${h.active}" else "—",1235f,385f,22f,if(h.faults==0) GREEN else RED,right,true)
            val healthItems=listOf(
                Triple("Awaiting",h.count(PidHealthEvidence.Status.WAITING),MUTED),
                Triple("Invalid",h.count(PidHealthEvidence.Status.INVALID),RED),
                Triple("Missing",h.count(PidHealthEvidence.Status.MISSING),RED))
            healthItems.forEachIndexed { i,item ->
                val x=682f+i*185f
                text(c,item.first,x,412f,15f,MUTED)
                text(c,if(d.connected) item.second.toString() else "—",x,437f,22f,item.third,bold=true)
            }
            rect(c,20f,42f,1240f,34f,BOX,7f)
            icon(c,48f,59f,1,AcquisitionStatus.badgeForeground)
            text(c,AcquisitionStatus.heading,75f,65f,16f,ICE,bold=true,max=260f)
            val sourceItems=listOf(if(d.connected) "Bluetooth: Connected" else "Bluetooth: —",
                if(d.connected) "ECU: Responding" else "ECU: Disconnected",
                "Source: "+AcquisitionStatus.name,AcquisitionStatus.inactive+": Inactive")
            sourceItems.forEachIndexed { i,s ->
                val x=365f+i*220f
                p.color=if(i==2 || (i<2 && d.connected)) GREEN else MUTED
                c.drawOval(x-14f-5f/WIDTH_FRACTION,54f,x-14f+5f/WIDTH_FRACTION,64f,p)
                text(c,s,x,65f,15f,if(p.color==GREEN) GREEN else MUTED,max=185f)
            }
            rect(c,20f,456f,1240f,38f,BOX,6f)
            text(c,"ROAD DATA",38f,481f,16f,ICE,bold=true)
            roadBar(c,180f,466f,920f,10f,d.roads)
            text(c,percent(d.roads.agreementPercent),1238f,482f,19f,
                if (d.roads.total > 0) RoadSourcePalette.AGREED else MUTED,right,max=100f)
            c.restore()
        }
    }
    companion object {
        private const val WIDTH_FRACTION=0.725f
        private const val DESIGN_HEIGHT=526f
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
