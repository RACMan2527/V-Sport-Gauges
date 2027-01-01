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
    private val native = AcquisitionStatus.direct
    private var page = 0
    private var offset = 0
    private var notice = ""
    private var testWasActive=false
    private fun tab(label: String, action: () -> Unit) = TextView(context).apply {
        text=label
        gravity=Gravity.CENTER
        isFocusable=true
        setTypeface(Typeface.DEFAULT_BOLD)
        setTextColor(Color.WHITE)
        setOnClickListener { action() }
    }
    private val overviewTab=tab("Overview") { select(0) }
    private val acquisitionTab=tab("Acquisition") { select(1) }
    private val bundlesTab=tab("Bundles") { select(3) }
    private val testTab=tab("PID Performance Test") { select(2) }
    private val content=Content(context)
    private val testButton=tab("Start test") { activate() }
    private val nextButton=tab("Next") { advance() }
    private fun pages(): Int {
        val count=when(page) {
            2 -> PidPerformance.screen.let {
                if(!it.active && it.schedule.isNotEmpty())
                    return ((it.schedule.size+4)/5+(it.results.size+4)/5).coerceAtLeast(1)
                it.results.size
            }
            3 -> BundleStatus.current.rows.size
            else -> NativeRates.latest.physical.size
        }
        return ((count+4)/5).coerceAtLeast(1)
    }
    private fun controls() {
        val test=PidPerformance.screen
        val pages=pages()
        if(page==2 && testWasActive && !test.active) offset=0
        testWasActive=test.active
        offset=if(page==2 && test.active) pages-1 else offset.coerceIn(0,pages-1)
        testButton.visibility=if(page==2) View.VISIBLE else View.GONE
        testButton.text=if(test.active) "Stop test" else if(test.results.isEmpty()) "Start test" else "Run again"
        nextButton.visibility=if(page!=0 && pages>1 && !test.active) View.VISIBLE else View.GONE
        nextButton.text="Next  ${offset+1}/$pages"
        content.invalidate()
    }
    private fun advance() { offset=(offset+1)%pages(); controls() }
    private fun select(index: Int) {
        if(page==2 && index!=2) PidPerformance.stop("Stopped")
        page=index; offset=0; notice=""
        overviewTab.isSelected=index==0
        acquisitionTab.isSelected=index==1
        testTab.isSelected=index==2
        bundlesTab.isSelected=index==3
        controls()
    }
    fun rotate(direction: Int): Boolean {
        if (!native) return false
        val tabs=listOf(0,1,3,2)
        if (direction<0 && page==2 && !PidPerformance.screen.active && pages()>1) advance()
        else if(direction!=0) select(tabs[(tabs.indexOf(page)+(if(direction<0) 1 else -1)).coerceIn(0,tabs.lastIndex)])
        return true
    }
    fun activate(): Boolean {
        if (!native || page==0) return false
        if (page==1 || page==3) { advance(); return true }
        notice=""
        when {
            PidPerformance.screen.active -> PidPerformance.stop("Stopped")
            !data.connected || NativeFeed.standby -> notice="Waiting for ECU"
            AplStatus.state()==AplRecorder.State.RECORDING -> notice="APL recording · Try later"
            else -> { offset=0; PidPerformance.start() }
        }
        controls()
        return true
    }
    override fun onDetachedFromWindow() {
        if(page==2) PidPerformance.stop("Stopped")
        super.onDetachedFromWindow()
    }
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
        if (native) {
            addView(overviewTab); addView(acquisitionTab); addView(bundlesTab); addView(testTab)
            for(button in listOf(testButton,nextButton)) {
                button.background=QuickControlsTheme.surface(context,QuickControlsTheme.SELECTED,6)
                addView(button,LayoutParams(1,1))
            }
            select(0)
        }
    }
    private fun scale(w: Int,h: Int) = minOf(w/(1280f*WIDTH_FRACTION),h/DESIGN_HEIGHT).coerceAtLeast(0f)
    override fun onMeasure(widthMeasureSpec: Int,heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        if (native) {
            val k = minOf(w/1280f,h/555f)
            fun place(view: View,x: Int,y: Int,width: Int,height: Int) {
                val lp = view.layoutParams as LayoutParams
                lp.leftMargin = ((w-1280*k)/2+x*k).roundToInt()
                lp.topMargin = ((h-555*k)/2+y*k).roundToInt()
                lp.width = (width*k).roundToInt()
                lp.height = (height*k).roundToInt()
                if (view is TextView) view.setTextSize(TypedValue.COMPLEX_UNIT_PX,26*k)
            }
            place(content,0,0,1280,555)
            place(backView,16,10,125,54)
            place(overviewTab,151,10,155,54)
            place(acquisitionTab,311,10,183,54)
            place(bundlesTab,499,10,147,54)
            place(testTab,651,10,310,54)
            place(testButton,1020,83,225,60)
            place(nextButton,1050,485,205,60)
            super.onMeasure(widthMeasureSpec,heightMeasureSpec)
            return
        }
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
    private var availability: String? = null
    fun update(value: Data) {
        data = value
        val now = android.os.SystemClock.elapsedRealtime()
        val ignition = AcquisitionStatus.ignition(value.connected, now)
        engineLabel = if (value.connected) SourceIgnition.displayState(NativeFeed.freshIgnition(now),EngineState.state(now)) ?: value.engine else value.engine
        history = SessionDeliveryHistory.process.snapshot()
        ignitionLabel = "Ignition 22F085  $ignition"
        if (native) {
            val f = value.fuelRate
            val rates = NativeRates.latest
            val state = "connected=${value.connected} standby=${NativeFeed.standby} rpm=${value.rpm!=null} " +
                "runtime=${value.runtime.isNotBlank()} ignition=$ignition errors=${value.errors!=null} " +
                "perf=${rates.rows.firstOrNull { it.name=="Performance" }?.hz!=null} fresh=${rates.fresh!=null} " +
                "source=${f?.sourceLabel} flow=${f?.litersPerHour!=null} ecu=${f?.ecuCurrent!=null} maf=${f?.mafCurrent!=null} " +
                "ecuAvg=${f?.ecuAverage!=null} mafAvg=${f?.mafAverage!=null} road=${value.roads.agreementPercent!=null}"
            if (state != availability) {
                availability = state
                val frame = NativeFeed.frame
                val pending = AcquisitionStatus.preview
                DiagnosticLog.event("OVERVIEW_AVAILABILITY", "$state frameAgeMs=${frame?.let { now-it.elapsed }} " +
                    "pending=${pending!=null} ecuAgeMs=${(pending?.ecu ?: frame?.sample?.ecuFuelRate)?.let { now-it.at }} " +
                    "mafAgeMs=${(pending?.maf ?: frame?.sample?.mafFuelRate)?.let { now-it.at }}")
            }
        }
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
        if (native) {
            val summary = NativeRates.latest
            content.contentDescription = "Native OBD. $engineLabel. $ignitionLabel. " +
                "Session PID incidents: invalid ${history.invalidIncidents}, missing ${history.missingIncidents}. Invalid replies ${history.invalid}, missing replies ${history.missing}, faults ${history.faults}, recovered ${history.recovered}. " +
                if (NativeFeed.standby) "Standby. Monitoring ignition and RPM." else "${h.responding} of ${h.active} responding. " +
                if(page==3) BundleStatus.current.let { b -> b.title+". "+b.rows.joinToString(". ") { "${it.slot} ${it.members} ${it.command} ${it.status}" } }
                else if(page==2) PidPerformance.screen.let { test ->
                    test.message+". "+test.capacity.orEmpty()+". "+test.schedule.joinToString(". ") {
                        it.slot+" "+it.command+" "+it.members+" "+number(it.hz)+" Hz average "+it.averageMs+" ms"
                    }
                } else summary.physical.joinToString(". ") {
                    it.name+" "+number(it.hz)+" per second "+it.status
                }
            controls()
        }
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
        private fun nativePanel(c: Canvas) {
            val d=data
            val h=d.health
            val rates=NativeRates.latest
            val perf=rates.rows.firstOrNull { it.name=="Performance" }
            val active=if (rates.alert) ICE else GREEN
            val k=minOf(width/1280f,height/555f)
            if(k<=0f) return
            c.save()
            c.scale(k,k)
            fun box(x:Int,y:Int,w:Int,h:Int,color:Int=BOX,r:Int=8) {
                p.color=color; p.style=Paint.Style.FILL
                c.drawRoundRect(RectF(x.toFloat(),y.toFloat(),(x+w).toFloat(),(y+h).toFloat()),r.toFloat(),r.toFloat(),p)
            }
            fun label(x:Int,y:Int,v:String,limit:Int,size:Int=24,color:Int=Color.WHITE,bold:Boolean=false,right:Boolean=false) {
                p.textScaleX=1f; p.textSize=size.toFloat(); p.color=color
                p.style=Paint.Style.FILL
                p.textAlign=if(right) Paint.Align.RIGHT else Paint.Align.LEFT
                p.typeface=if(bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                val w=p.measureText(v)
                if(w>limit) p.textSize*=limit/w
                c.drawText(v,x.toFloat(),y-(p.ascent()+p.descent())/2,p)
            }
            val parked = NativeFeed.standby && d.connected
            fun value(v:Double?)=if(d.connected && !parked) number(v) else "—"
            box(0,0,1280,555,BG,0)
            val tabX=listOf(151,311,651,499)[page]
            val tabW=listOf(155,183,310,147)[page]
            box(tabX,10,tabW,54)
            box(tabX+12,60,tabW-24,4,ICE)
            label(988,37,if(d.connected) "● BT" else "BT —",85,24,if(d.connected) GREEN else MUTED)
            label(1080,37,if(d.connected) "● ECU online" else "ECU offline",182,24,if(d.connected) GREEN else MUTED)
            if(page==3) {
                val b=BundleStatus.current
                box(16,77,1248,73)
                label(34,113,when { !d.connected -> "ECU offline"; parked -> "Standby"; else -> b.title },380,28,ICE,true)
                label(438,113,b.caption,800,23,Color.WHITE)
                label(34,180,"Order",112,22,ICE,true)
                label(161,180,"Request",190,22,ICE,true)
                label(367,180,"Signals",506,22,ICE,true)
                label(904,180,"Test ms",155,22,ICE,true)
                label(1090,180,"Status",160,22,ICE,true)
                b.rows.drop(5*offset).take(5).forEachIndexed { i,row ->
                    val y=225+i*55
                    val color=if(row.slot=="Out" || row.status.startsWith("Missed")) YELLOW else if(row.slot.startsWith("Core")) GREEN else ICE
                    box(16,y-25,1248,51,if(i%2==0) BOX else BG,5)
                    label(34,y,row.slot,112,22,color,true)
                    label(161,y,row.command,190,21,Color.WHITE,true)
                    label(367,y,row.members,515,23,Color.WHITE)
                    label(904,y,row.time,160,22,Color.WHITE)
                    label(1090,y,row.status,160,21,color,true)
                }
                label(34,515,"Core every cycle · One rotating request · Test ms = median / 95th percentile",990,22,MUTED)
            } else if(page==2) {
                val t=PidPerformance.screen
                box(16,77,1248,73)
                label(36,113,notice.ifEmpty { t.message },720,30,ICE,true)
                if(t.count>0) label(982,113,"${t.index} / ${t.count}",200,27,Color.WHITE,true,true)
                if(t.results.isEmpty()) {
                    label(36,208,"Moving samples only · Stops pause the test",1180,31,Color.WHITE,true)
                    label(36,272,"Tests singles and bundles, then 30 moving seconds of mixed traffic.",1180,26)
                    label(36,326,"Speed, RPM, ignition and fuel continue. Other gauges and APL may miss data.",1190,25,MUTED)
                    label(36,380,"A new reply can contain the same value. ECU sample time is unknown.",1190,25,MUTED)
                    label(36,442,"Leaving this tab stops the run. Results are logged automatically.",1190,25,ICE)
                } else if(!t.active && t.schedule.isNotEmpty() && offset<(t.schedule.size+4)/5) {
                    val cols=listOf(35,194,400,854,1035,1242)
                    listOf("Schedule","Request","Signals","Rate Hz","Avg ms","P95 ms").forEachIndexed { i,v ->
                        label(cols[i],183,v,if(i==2) 350 else 155,22,ICE,true,i>=3)
                    }
                    t.schedule.drop(5*offset).take(5).forEachIndexed { i,row ->
                        val y=226+i*55
                        box(16,y-25,1248,51,if(i%2==0) BOX else BG,5)
                        label(35,y,row.slot,150,21,if(row.slot=="Every cycle") GREEN else ICE,true)
                        label(194,y,row.command,198,20,Color.WHITE,true)
                        val members=row.members.split(" + ")
                        if(members.size>3) {
                            label(400,y-11,members.take(3).joinToString(" · "),365,22,Color.WHITE)
                            label(400,y+12,members.drop(3).joinToString(" · "),365,22,Color.WHITE)
                        } else label(400,y,members.joinToString(" · "),365,22,Color.WHITE)
                        label(854,y,number(row.hz),90,25,Color.WHITE,true,true)
                        label(1035,y,row.averageMs?.toString() ?: "—",150,25,Color.WHITE,false,true)
                        label(1242,y,row.p95?.toString() ?: "—",155,25,Color.WHITE,false,true)
                    }
                    label(35,497,t.capacity ?: "Mixed workload",990,22,ICE)
                    label(35,530,t.duty ?: "Every-cycle + one rotating request · Mixed average / P95",990,21,MUTED)
                } else {
                    val schedulePages=if(t.active) 0 else (t.schedule.size+4)/5
                    val cols=listOf(35,441,604,758,916,1080,1242)
                    listOf("PID / request","OK / tries","Normal","Test","Reply","Changes","Δ value").forEachIndexed { i,v ->
                        label(cols[i],183,v,if(i==0) 268 else 143,24,ICE,true,i>0)
                    }
                    t.results.drop(5*(offset-schedulePages).coerceAtLeast(0)).take(5).forEachIndexed { i,row ->
                        val y=226+i*55
                        box(16,y-25,1248,51,if(i%2==0) BOX else BG,5)
                        label(35,y-10,row.name,268,23,Color.WHITE,true)
                        label(35,y+13,row.command + (row.comparison?.let { " · $it" } ?: ""),268,if (row.command.length>10) 15 else 18,if (row.ok==0 || row.ok<row.attempts) YELLOW else ICE)
                        listOf("${row.ok} / ${row.attempts}",row.normal?.toString(),row.interval?.toString(),
                            row.median?.toString(),row.changes.toString(),row.changeInterval?.toString()).forEachIndexed { j,v ->
                            label(cols[j+1],y,v ?: "—",142,26,if(j==0 && row.ok<row.attempts) YELLOW else Color.WHITE,false,true)
                        }
                    }
                    label(35,515,t.capacity ?: "ms · Median reply includes routing · Savings vs. summed single reads",1120,23,if(t.capacity==null) MUTED else ICE)
                }
            } else if(page==1) {
                box(16,77,1248,73)
                label(36,114,"PERFORMANCE",214,24,ICE,true)
                label(261,114,value(perf?.hz)+" sets/s",198,32,active,true)
                label(471,114,"Target "+number(rates.performanceGoal)+"/s",225,25,MUTED)
                label(1243,114,rates.minimumSets.toString()+"+ sets in "+percent(rates.achieved)+" of seconds",500,25,Color.WHITE,true,true)
                val cols=listOf(35,464,651,815,981,1240)
                listOf("Physical PID","Hz / Target","Interval","Reply","Age","Status").forEachIndexed { i,v ->
                    label(cols[i],182,v,if(i==0) 274 else 155,24,ICE,true,i>0)
                }
                if(parked) label(36,245,"Standby · Monitoring ignition and RPM",900,27,MUTED)
                else if(!d.connected || rates.physical.isEmpty()) label(36,245,"Waiting for acquisition",700,27,MUTED)
                else rates.physical.drop(5*offset).take(5).forEachIndexed { i,row ->
                    val y=226+i*55
                    box(16,y-25,1248,51,if(i%2==0) BOX else BG,5)
                    label(35,y-10,row.name,275,23,Color.WHITE,true)
                    label(35,y+13,row.command,275,20,ICE)
                    label(464,y,number(row.hz)+" / "+number(row.targetHz),164,24,Color.WHITE,false,true)
                    label(651,y,row.interval?.roundToInt()?.toString() ?: "—",154,26,Color.WHITE,false,true)
                    label(815,y,row.response?.toString() ?: "—",138,26,Color.WHITE,false,true)
                    label(981,y,row.age?.toString() ?: "—",140,26,Color.WHITE,false,true)
                    val status=when(row.status) {
                        "Missing","Invalid" -> "Failed · ${row.status}"
                        else -> row.status
                    }
                    val color=when(row.status) {
                        "Responding","Session" -> GREEN
                        "Overdue" -> YELLOW
                        "Below target" -> ICE
                        "Missing","Invalid","Expired" -> RED
                        else -> MUTED
                    }
                    label(1240,y,status,230,25,color,true,true)
                }
                val apl=AplStatus.recorderStats()
                val readiness=if(AplStatus.state()==AplRecorder.State.RECORDING) "Recording"
                    else if(apl?.triggerReady==true) "Ready" else apl?.reason ?: "Inactive"
                label(35,499,(if(rates.calibrated) "Measured test targets" else "Uncalibrated policy targets")+" · Interval / reply / age in ms · 10 s window",995,22,MUTED)
                label(35,531,"APL trigger · $readiness",975,23,ICE)
            } else {
                for(x in listOf(16,646)) { box(x,77,618,169); box(x,257,618,204) }
                label(36,106,"ENGINE",175,24,ICE,true)
                label(614,106,engineLabel,362,26,if(d.connected) GREEN else MUTED,true,true)
                label(36,156,(d.rpm?.toString() ?: "—")+" RPM",280,40,Color.WHITE,true)
                label(614,156,"Runtime  "+d.runtime.ifBlank { "—" },303,30,Color.WHITE,true,true)
                box(36,188,578,1,TRACK)
                label(36,216,ignitionLabel,345)
                label(614,216,"Remote start  "+d.remote,225,24,Color.WHITE,false,true)
                label(666,106,"ACQUISITION",255,24,ICE,true)
                label(1244,106,if(parked) "Standby" else "Automatic",200,24,MUTED,false,true)
                listOf(value(perf?.hz),value(rates.fresh),d.errors?.toString() ?: "—").forEachIndexed { i,v ->
                    val x=828+196*i
                    label(x,158,v,162,43,if(parked) MUTED else if(i==2 && (d.errors ?: 0)>0) RED else if(i==0) active else GREEN,true,true)
                    label(x,215,listOf("Perf. sets/s","Fresh PIDs/s","Errors")[i],175,24,MUTED,false,true)
                }
                val f=d.fuelRate
                label(36,287,"FUEL FLOW",160,24,ICE,true)
                label(613,287,fuelSource(d)+"  "+fuelNumber(f?.gallonsPerHour)+" gal/h · "+fuelNumber(f?.litersPerHour)+" L/h",406,24,Color.WHITE,true,true)
                label(36,336,"US gal/h",180,24,MUTED)
                label(396,336,"Current",140,24,MUTED,false,true)
                label(612,336,"Session avg",190,24,MUTED,false,true)
                box(36,357,576,1,TRACK)
                fun fuel(y:Int,name:String,current:Double?,average:Double?) {
                    label(36,y,name,214,26)
                    label(396,y,fuelNumber(current),135,27,Color.WHITE,true,true)
                    label(612,y,fuelNumber(average),170,27,Color.WHITE,true,true)
                }
                fuel(385,if(NativeSource.protocol==7) "ECU · 22005E" else "ECU · 015E",f?.ecuCurrent,f?.ecuAverage)
                fuel(432,"MAF · 0110",f?.mafCurrent,f?.mafAverage)
                label(666,281,"PID HEALTH",200,24,ICE,true)
                if(parked) {
                    label(1244,281,"Standby",365,27,MUTED,true,true)
                    label(666,305,"Monitoring ignition and RPM",578,22,MUTED)
                } else {
                    label(1244,281,if(d.connected) "${h.responding} / ${h.active} responding" else "—",365,27,if(h.faults>0) RED else GREEN,true,true)
                    box(666,303,578,8,TRACK)
                    if(h.active>0) box(666,303,578*h.responding/h.active,8,GREEN)
                    val waiting=h.count(PidHealthEvidence.Status.WAITING)
                    label(666,334,"Awaiting   "+waiting,185,22)
                }
                listOf(history.invalidIncidents,history.missingIncidents).forEachIndexed { i,count ->
                    label(862+196*i,334,listOf("Invalid events","Missing events")[i]+"   "+count,185,22,if(count>0) RED else Color.WHITE)
                }
                box(666,356,578,1,TRACK)
                label(666,382,"Invalid replies   "+history.invalid,284,25)
                label(1244,382,"Missing replies   "+history.missing,280,25,Color.WHITE,false,true)
                label(666,427,"Session faults   "+history.faults,284,25)
                label(1244,427,"Recovered   "+history.recovered,280,25,Color.WHITE,false,true)
                box(16,473,1248,68)
                label(36,507,"ROAD DATA",156,24,ICE,true)
                val colors=listOf(RoadSourcePalette.AGREED,RoadSourcePalette.OSM,RoadSourcePalette.STATE,RoadSourcePalette.ASSUMED)
                listOf("Agree","OSM","State","Assumed").forEachIndexed { i,v ->
                    val x=listOf(209,337,456,569)[i]
                    box(x-6,501,12,12,colors[i])
                    label(x+15,507,v,120,23)
                }
                roadBar(c,717f,498f,407f,18f,d.roads)
                label(1244,507,percent(d.roads.agreementPercent),114,30,GREEN,true,true)
            }
            c.restore()
        }
        override fun onDraw(c: Canvas) {
            super.onDraw(c)
            if (native) return nativePanel(c)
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
