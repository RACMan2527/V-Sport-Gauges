package com.aatorque.stats

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
        val runtime: String = "", val errors: Int? = null,
        val health: NormalizedPidMonitor.Snapshot = NormalizedPidMonitor.Snapshot(),
        val reads: Double? = null, val torquePeak: Double? = null, val roads: Double? = null)
    private var data = Data()
    private val content = Content(context)
    private val backView = TextView(context).apply {
        text = "BACK"
        gravity = Gravity.CENTER
        setTextColor(ICE)
        setTypeface(typeface, Typeface.BOLD)
        includeFontPadding = false
        background = GradientDrawable().apply {
            setColor(Color.rgb(21,31,42)); setStroke(1, ICE); cornerRadius = 5f
        }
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
    private fun scale(w: Int,h: Int) = minOf(w/1280f,h/555f).coerceAtLeast(0f)
    override fun onMeasure(widthMeasureSpec: Int,heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val k = scale(w,h)
        val kx = k*WIDTH_FRACTION
        val left = (w-1280*kx)/2
        val top = (h-555*k)/2
        val contentLp = content.layoutParams as LayoutParams
        contentLp.width = (1280*kx).roundToInt().coerceAtLeast(1)
        contentLp.height = (555*k).roundToInt().coerceAtLeast(1)
        contentLp.leftMargin = left.roundToInt()
        contentLp.topMargin = top.roundToInt()
        val lp = backView.layoutParams as LayoutParams
        lp.width = (1240*kx).roundToInt().coerceAtLeast(1)
        lp.height = (32*k).roundToInt().coerceAtLeast(1)
        lp.leftMargin = (left+20*kx).roundToInt()
        lp.topMargin = (top+514*k).roundToInt()
        backView.setTextSize(TypedValue.COMPLEX_UNIT_PX,21*k)
        super.onMeasure(widthMeasureSpec,heightMeasureSpec)
    }
    fun update(value: Data) {
        data = value
        val h = value.health
        content.contentDescription = "Live diagnostics. ${value.ecu}. Engine Run Time: ${value.runtime}. " +
            "Adapter errors: ${value.errors ?: "unknown"}. Active PIDs: ${h.active}. " +
            "V-Sport Reads: ${number(value.reads)} PID/s. Torque Peak Rate: ${number(value.torquePeak)} PID/s. " +
            "Global PID delivery: ${percent(h.efficiency)}, ${h.intervalScored} of ${h.periodic-h.heldCaches} eligible periodic PIDs measured; ${h.heldCaches} valid held caches. " +
            "Polling efficiency: ${percent(h.pollingEfficiency)}. Fastest PID: ${h.fastest?.id ?: "unknown"}. Source interval: ${ms(h.fastest?.referenceMs)}. Configured: ${ms(h.fastest?.delayMs)}. Actual: ${ms(h.fastest?.actualMs)}. Fresh: ${percent(h.fresh)}. Cached: ${percent(h.cached)}. Bad: ${percent(h.bad)}. " +
            "Roads Agree: ${percent(value.roads)}."
        content.invalidate()
    }
    private fun number(x: Double?) = x?.takeIf { it.isFinite() }?.let { String.format(Locale.US,"%.1f",it) } ?: "—"
    private fun ms(x: Double?) = x?.takeIf { it.isFinite() }?.let { number(it)+" ms" } ?: "—"
    private fun percent(x: Double?) = when {
        x == null || !x.isFinite() -> "—"
        x > 0 && x < 0.1 -> "<0.1%"
        else -> number(x)+"%"
    }
    private fun alarmColor(mode: PollingPerformanceMonitor.Mode) = when (mode) {
        PollingPerformanceMonitor.Mode.HIDDEN -> GREEN
        PollingPerformanceMonitor.Mode.BLUE -> ICE
        PollingPerformanceMonitor.Mode.YELLOW -> YELLOW
        PollingPerformanceMonitor.Mode.RED -> RED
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
        override fun onDraw(c: Canvas) {
            super.onDraw(c)
            // Content is already measured to the compressed panel bounds.
            val k=minOf(width/(1280f*WIDTH_FRACTION),height/555f)
            if (k<=0f) return
            c.save()
            val kx=k*WIDTH_FRACTION
            c.translate((width-1280*kx)/2,(height-555*k)/2)
            c.scale(kx,k)
            val d=data; val h=d.health; val right=Paint.Align.RIGHT; val center=Paint.Align.CENTER
            rect(c,0f,0f,1280f,555f,BG,8f)
            text(c,"LIVE DIAGNOSTICS",640f,30f,25f,ICE,center,true)
            rect(c,20f,37f,1240f,1.5f,ICE)
            rect(c,20f,45f,1240f,45f,BOX,7f)
            p.color=if(d.connected) GREEN else YELLOW
            // Keep the ECU indicator round despite the narrower layout.
            val dotRadiusX=6f/WIDTH_FRACTION
            c.drawOval(40f-dotRadiusX,61f,40f+dotRadiusX,73f,p)
            text(c,d.ecu,55f,75f,23f,max=360f)
            text(c,"Engine Run Time: "+d.runtime,640f,75f,23f,align=center,max=400f)
            text(c,"Adapter Errors: "+(d.errors?.toString() ?: "—"),1240f,75f,23f,
                if ((d.errors ?: 0)>0) YELLOW else Color.WHITE,right,max=350f)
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
            val eff=h.efficiency
            text(c,"Global PID Delivery",685f,155f,23f,max=365f)
            text(c,percent(eff),1238f,155f,29f,if(eff==null) MUTED else alarmColor(NormalizedPidMonitor.mode(eff)),right,true,max=165f)
            val bx=685f; val bw=553f
            if (eff==null) rect(c,bx,171f,bw,25f,TRACK,3f)
            else {
                rect(c,bx,171f,bw*.5f,25f,RED)
                rect(c,bx+bw*.5f,171f,bw*.25f,25f,YELLOW)
                rect(c,bx+bw*.75f,171f,bw*.15f,25f,BLUE)
                rect(c,bx+bw*.9f,171f,bw*.1f,25f,GREEN)
                val mark=bx+bw*((eff-80.0)/20.0).coerceIn(0.0,1.0).toFloat()
                rect(c,mark-2f,163f,4f,40f,Color.WHITE)
            }
            for(v in listOf(80,90,95,98,100)) {
                val labelY=when(v){98->212f;100->229f;else->222f}
                text(c,if(v==80) "≤80%" else "$v%",bx+bw*(v-80)/20f,labelY,17f,MUTED,
                    when(v){80->Paint.Align.LEFT;100->right;else->center},
                    max=if(v>=95) 57f else Float.MAX_VALUE)
            }
            // Indicate a partial learning window without presenting it as a full
            // aggregate; indicate a per-PID alarm override independently of score.
            val note=when {
                h.deliveryReason=="sustained_pid_fault" -> "PID fault"
                h.deliveryReason=="inactive" -> "Engine inactive"
                h.heldCaches>0 -> "${h.heldCaches} valid cached"
                h.intervalScored<h.periodic -> "Learning ${h.intervalScored}/${h.periodic}"
                h.qualityScored<h.rows.size && h.rows.isNotEmpty() -> "Quality learning"
                else -> ""
            }
            if(note.isNotEmpty()) text(c,note,1238f,129f,17f,if(note=="PID fault") alarmColor(h.mode) else MUTED,right,max=220f)
            rect(c,20f,248f,1240f,205f,BOX,8f)
            text(c,"PID HEALTH",38f,277f,20f,ICE,bold=true)
            val fast=h.fastest
            val name=fast?.id?.let { PidValidator.displayName(it) }
            val reference=fast?.referenceMs
            val actual=fast?.takeIf { it.gauge }?.actualMs
            val configured=fast?.delayMs
            val polling=h.pollingEfficiency
            text(c,"Polling Efficiency",38f,305f,22f,max=380f)
            text(c,percent(polling),635f,305f,26f,if(polling==null) MUTED else alarmColor(h.pollingMode),right,true,max=165f)
            val px=38f; val pw=597f
            if(polling==null) rect(c,px,315f,pw,16f,TRACK,3f)
            else {
                rect(c,px,315f,pw*.5f,16f,RED)
                rect(c,px+pw*.5f,315f,pw*.25f,16f,YELLOW)
                rect(c,px+pw*.75f,315f,pw*.15f,16f,BLUE)
                rect(c,px+pw*.9f,315f,pw*.1f,16f,GREEN)
                val mark=px+pw*((polling-80.0)/20.0).coerceIn(0.0,1.0).toFloat()
                rect(c,mark-2f,310f,4f,26f,Color.WHITE)
            }
            for(v in listOf(80,90,95,98,100)) {
                text(c,if(v==80) "≤80%" else "$v%",px+pw*(v-80)/20f,
                    if(v==98) 341f else 352f,15f,MUTED,
                    when(v){80->Paint.Align.LEFT;100->right;else->center},max=55f)
            }
            text(c,"Fastest PID: "+(name ?: "—"),38f,374f,20f,max=597f)
            text(c,"Source interval",38f,395f,20f)
            text(c,ms(reference),635f,395f,22f,ICE,right,true,max=165f)
            text(c,"Configured / Actual",38f,417f,20f,max=285f)
            text(c,number(configured)+" / "+number(actual)+" ms",635f,417f,22f,Color.WHITE,right,true,max=300f)
            val overhead=if(configured!=null && actual!=null) actual-configured else null
            val headroom=if(reference!=null && actual!=null) reference-actual else null
            text(c,"Overhead",38f,441f,19f,max=140f)
            text(c,ms(overhead),290f,441f,20f,ICE,right,true,max=115f)
            text(c,"Timing headroom",310f,441f,19f,max=195f)
            // Negative headroom can be an intentional manual setting. The
            // polling score, not a source-interval comparison, signals a fault.
            text(c,ms(headroom),635f,441f,20f,if(headroom==null) MUTED else ICE,right,true,max=125f)
            rect(c,660f,287f,1f,151f,TRACK)
            listOf(Triple("Fresh",h.fresh,GREEN),Triple("Cached",h.cached,ICE),Triple("Bad",h.bad,RED)).forEachIndexed { i,m ->
                val y=295f+i*58f
                text(c,m.first,685f,y,23f)
                text(c,percent(m.second),1238f,y,26f,m.third,right)
                bar(c,685f,y+12f,553f,19f,m.second,m.third)
            }
            rect(c,20f,464f,1240f,39f,BOX,6f)
            text(c,"ROAD DATA",38f,490f,20f,ICE,bold=true,max=175f)
            text(c,"Roads Agree",225f,490f,21f,max=155f)
            bar(c,400f,476f,745f,15f,d.roads,ICE)
            text(c,percent(d.roads),1238f,491f,24f,Color.WHITE,right,max=87f)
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
