package com.aatorque.stats

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Screenshot-matched 960 x 472 design coordinates, scaled to the measured dashboard.
 * The screenshot's outer white page is not part of the automotive screen. */
internal class AplPlaybackView(context: Context, private val run: AplPlayback.Run,
                              title: String, private val stationary: () -> Boolean,
                              private val close: (Boolean) -> Unit) : View(context) {
    private val handler = Handler(Looper.getMainLooper())
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bg = 0xff07090c.toInt()
    private val blue = 0xff8dbce8.toInt()
    private val gray = 0xff8b99a8.toInt()
    private val grid = 0xff222a32.toInt()
    private val white = 0xfff3f3f3.toInt()
    private val power = 0xff8dbce8.toInt()
    private val torque = 0xfff5b34c.toInt()
    private val rpm = 0xffb3dba5.toInt()
    private val gear = 0xffda8cdb.toInt()
    private val heading = title.replace(Regex(", [0-9]{4} +"), " · ").uppercase(Locale.US)
    private val speeds = doubleArrayOf(0.5, 1.0, 2.0)
    private var speedIndex = 1
    private var position = 0L
    private var anchorPosition = 0L
    private var anchorClock = SystemClock.elapsedRealtime()
    private var playing = true
    private var focus = AplPlaybackNavigation.SCRUB
    private var showFocus = false
    private var scrubbing = false
    private var choosing = false
    private var option = 0
    private var peaks = false
    private val defaultChannels = linkedSetOf(AplPlayback.Channel.POWER, AplPlayback.Channel.TORQUE,
        AplPlayback.Channel.RPM, AplPlayback.Channel.SPEED, AplPlayback.Channel.GEAR)
    private val channels = LinkedHashSet(defaultChannels)
    private val ranges = AplPlayback.Channel.values().associateWith(run::range)
    private val tick = object : Runnable {
        override fun run() {
            if (!stationary()) { close(true); return }
            if (playing) {
                syncClock()
                if (position >= run.durationMs) playing = false
                invalidate()
            }
            handler.postDelayed(this, if (playing) 40L else 250L)
        }
    }
    init {
        setBackgroundColor(bg)
        isClickable = true
        contentDescription = "APL playback. Rotate to scrub; directional presses select controls. Center activates the selected control."
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        anchorClock = SystemClock.elapsedRealtime()
        handler.post(tick)
    }
    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }
    private fun syncClock() {
        val now = SystemClock.elapsedRealtime()
        if (playing) position = AplPlayback.elapsed(anchorPosition, anchorClock, now, speeds[speedIndex], run.durationMs)
        anchorPosition = position
        anchorClock = now
    }
    private fun seek(value: Long) {
        position = value.coerceIn(0L,run.durationMs)
        anchorPosition = position
        anchorClock = SystemClock.elapsedRealtime()
        playing = false
        invalidate()
    }
    private fun replay() {
        seek(0)
        playing = true
        invalidate()
    }
    private fun togglePlay() {
        syncClock()
        if (position >= run.durationMs) replay() else playing = !playing
        invalidate()
    }
    private fun cycleSpeed() {
        syncClock()
        speedIndex = (speedIndex + 1) % speeds.size
        invalidate()
    }
    fun rotate(direction: Int) {
        showFocus = true
        if (choosing) option = QuickMenuNavigation.rotate(option,direction,13)
        else if (focus == AplPlaybackNavigation.SCRUB) {
            syncClock()
            seek(AplPlaybackNavigation.scrub(position, direction, run))
        } else focus = QuickMenuNavigation.rotate(focus,direction,7)
        invalidate()
    }
    fun directional(direction: AplPlaybackNavigation.Direction) {
        showFocus = true
        if (choosing) option = AplPlaybackNavigation.moveOption(option, direction)
        else {
            scrubbing = false
            focus = AplPlaybackNavigation.move(focus, direction)
        }
        invalidate()
    }
    fun select() {
        if (choosing) {
            when (option) {
                in 0..9 -> {
                    val c = AplPlayback.Channel.values()[option]
                    if (c in channels) { if (channels.size > 1) channels.remove(c) } else channels.add(c)
                }
                10 -> { channels.clear(); channels.addAll(defaultChannels); peaks = false }
                11 -> peaks = !peaks
                else -> { choosing = false; option = 0; focus = AplPlaybackNavigation.SCRUB }
            }
        } else when (focus) {
            0 -> togglePlay()
            1 -> cycleSpeed()
            2 -> close(false)
            3 -> replay()
            4 -> togglePlay()
            5 -> seek(run.durationMs)
            6 -> { syncClock(); playing = false; choosing = true; option = 0 }
        }
        invalidate()
    }
    fun back() {
        if (choosing) { choosing = false; option = 0; focus = AplPlaybackNavigation.SCRUB; invalidate() }
        else if (scrubbing) { scrubbing = false; invalidate() }
        else close(false)
    }

    private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int,
                     align: Paint.Align = Paint.Align.LEFT, bold: Boolean = false) {
        paint.style = Paint.Style.FILL; paint.color = color; paint.textSize = size
        paint.textAlign = align; paint.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        c.drawText(s,x,y,paint)
    }
    private fun line(c: Canvas, x: Float, y: Float, x2: Float, y2: Float, color: Int, stroke: Float = 1f) {
        paint.style = Paint.Style.STROKE; paint.color = color; paint.strokeWidth = stroke
        c.drawLine(x,y,x2,y2,paint)
    }
    private fun rect(c: Canvas, l: Float, t: Float, r: Float, b: Float, color: Int, radius: Float = 0f,
                     outline: Boolean = false) {
        paint.style = if (outline) Paint.Style.STROKE else Paint.Style.FILL
        paint.strokeWidth = 1.5f; paint.color = color
        c.drawRoundRect(l,t,r,b,radius,radius,paint)
    }
    private fun color(ch: AplPlayback.Channel): Int = when (ch) {
        AplPlayback.Channel.POWER -> power
        AplPlayback.Channel.TORQUE -> torque
        AplPlayback.Channel.RPM -> rpm
        AplPlayback.Channel.SPEED -> white
        AplPlayback.Channel.GEAR -> gear
        else -> ch.color
    }
    private fun value(ch: AplPlayback.Channel, row: AplPlayback.Row): String {
        val v = row.readings[ch]?.value ?: return "—"
        return when (ch) {
            AplPlayback.Channel.POWER -> "${v.roundToInt()} hp"
            AplPlayback.Channel.TORQUE -> "${v.roundToInt()} lb-ft"
            AplPlayback.Channel.RPM -> String.format(Locale.US,"%,d",v.roundToInt())
            AplPlayback.Channel.GEAR -> v.roundToInt().toString()
            else -> String.format(Locale.US,"%.1f",v) + if (ch.unit.isEmpty()) "" else " ${ch.unit}"
        }
    }
    private fun timeLabel(ms: Long): String {
        val secs=ms/1000.0
        val n=if (ms%1000L==0L) secs.toLong().toString() else String.format(Locale.US,"%.1f",secs)
        return (if (ms>0) "+" else "") + n + "s"
    }
    private fun x(t: Long): Float = 61f + ((t-run.firstMs)/run.durationMs.coerceAtLeast(1L).toDouble()*859f).toFloat()
    private fun trace(c: Canvas, ch: AplPlayback.Channel, end: Int, y: (Double)->Float) {
        var prior: Pair<Float,Float>? = null
        var peak: Pair<Float,Float>? = null
        var max = Double.NEGATIVE_INFINITY
        for (i in 0..end) {
            val row=run.rows[i]
            val reading=row.readings[ch]
            if (reading==null) { prior=null; continue }
            val px=x(row.relativeMs); val py=y(reading.value)
            prior?.let { (ox,oy) ->
                if (ch==AplPlayback.Channel.GEAR) {
                    line(c,ox,oy,px,oy,color(ch),2.25f)
                    line(c,px,oy,px,py,color(ch),2.25f)
                } else line(c,ox,oy,px,py,color(ch),2.25f)
            }
            prior=px to py
            if (!reading.cached && reading.value>max) { max=reading.value; peak=px to py }
        }
        if (peaks && ch!=AplPlayback.Channel.GEAR) peak?.let { (px,py) ->
            paint.style=Paint.Style.FILL; paint.color=color(ch)
            c.drawPath(Path().apply { moveTo(px,py-4);lineTo(px-4,py-10);lineTo(px+4,py-10);close() },paint)
        }
    }
    private fun drawTimeline(c: Canvas, top: Float, bottom: Float) {
        val span=run.durationMs
        val step=listOf(1000L,2000L,5000L,10000L,20000L,30000L,60000L).firstOrNull { span/it<=10 } ?: 60000L
        val ticks=sortedSetOf(run.firstMs,run.lastMs)
        var t=ceil(run.firstMs/step.toDouble()).toLong()*step
        while(t<=run.lastMs) {
            if (abs(t-run.firstMs)>step/3 && abs(t-run.lastMs)>step/3) ticks.add(t)
            t+=step
        }
        if (0L in run.firstMs..run.lastMs) ticks.add(0L)
        ticks.forEach { ms ->
            val px=x(ms)
            line(c,px,top,px,bottom,grid)
            text(c,timeLabel(ms),px,376f,11f,if(ms==0L) blue else 0xffb5c0cb.toInt(),Paint.Align.CENTER)
        }
        if (0L in run.firstMs..run.lastMs) {
            val tx=x(0)
            paint.pathEffect=DashPathEffect(floatArrayOf(5f,4f),0f)
            line(c,tx,top,tx,bottom,blue,1f)
            paint.pathEffect=null
            text(c,"TRIGGER",tx+5,top+10,9f,blue)
        }
    }
    private fun standardPlot(c: Canvas, end: Int) {
        val pMax=maxOf(500.0,ceil(maxOf(run.rows.maxOfOrNull { it.readings[AplPlayback.Channel.POWER]?.value ?: 0.0 } ?: 0.0,
            run.rows.maxOfOrNull { it.readings[AplPlayback.Channel.TORQUE]?.value ?: 0.0 } ?: 0.0)/100)*100)
        val pMin=minOf(-150.0,floor(minOf(ranges.getValue(AplPlayback.Channel.POWER).first,
            ranges.getValue(AplPlayback.Channel.TORQUE).first)/50)*50)
        // Reference has a visible negative region beneath zero; axes are fixed for the whole run.
        fun yp(v: Double)= (91+(pMax-v)/(pMax-pMin)*108).toFloat()
        val rpmMax=maxOf(5000.0,ceil((run.rows.maxOfOrNull { it.readings[AplPlayback.Channel.RPM]?.value ?: 0.0 } ?: 0.0)/1000)*1000)
        val speedMax=maxOf(80.0,ceil(ranges.getValue(AplPlayback.Channel.SPEED).second/20)*20)
        fun yr(v: Double)=(274-v/rpmMax*64).toFloat()
        fun ys(v: Double)=(274-v/speedMax*64).toFloat()
        fun yg(v: Double)=(359-v*6.45).toFloat()
        for (y in listOf(91f,113f,135f,157f,179f,199f,221f,243f,265f,285f,301f,320f,340f,359f))
            line(c,61f,y,920f,y,grid)
        listOf(pMax,pMax/2,0.0).forEach { v -> text(c,v.roundToInt().toString(),54f,yp(v)+4,10f,gray,Paint.Align.RIGHT) }
        text(c,"HP/TQ",54f,196f,10f,gray,Paint.Align.RIGHT)
        text(c,"${(rpmMax/1000).roundToInt()}k",54f,214f,10f,rpm,Paint.Align.RIGHT)
        text(c,"0",54f,278f,10f,rpm,Paint.Align.RIGHT)
        text(c,speedMax.roundToInt().toString(),928f,214f,10f,white)
        text(c,"0",928f,278f,10f,white)
        listOf(9,6,3).forEach { g -> text(c,g.toString(),54f,yg(g.toDouble())+4,10f,gear,Paint.Align.RIGHT) }
        drawTimeline(c,91f,359f)
        trace(c,AplPlayback.Channel.POWER,end,::yp)
        trace(c,AplPlayback.Channel.TORQUE,end,::yp)
        trace(c,AplPlayback.Channel.RPM,end,::yr)
        trace(c,AplPlayback.Channel.SPEED,end,::ys)
        trace(c,AplPlayback.Channel.GEAR,end,::yg)
        line(c,920f,87f,920f,359f,0xff777f87.toInt())
    }
    private fun alternatePlot(c: Canvas, end: Int, active: List<AplPlayback.Channel>, top: Float) {
        val groups=listOf(listOf(AplPlayback.Channel.POWER,AplPlayback.Channel.TORQUE),
            listOf(AplPlayback.Channel.RPM,AplPlayback.Channel.SPEED),
            listOf(AplPlayback.Channel.PEDAL,AplPlayback.Channel.THROTTLE,AplPlayback.Channel.LOAD),
            listOf(AplPlayback.Channel.TIMING,AplPlayback.Channel.OIL),
            listOf(AplPlayback.Channel.GEAR)).map { it.filter(active::contains) }.filter { it.isNotEmpty() }
        drawTimeline(c,top,359f)
        val lane=(359f-top)/groups.size
        groups.forEachIndexed { i, group ->
            val t=top+i*lane; val b=t+lane
            line(c,61f,b,920f,b,grid)
            group.forEachIndexed { j,ch ->
                val range=if(ch==AplPlayback.Channel.POWER||ch==AplPlayback.Channel.TORQUE)
                    minOf(ranges.getValue(AplPlayback.Channel.POWER).first,ranges.getValue(AplPlayback.Channel.TORQUE).first) to
                        maxOf(ranges.getValue(AplPlayback.Channel.POWER).second,ranges.getValue(AplPlayback.Channel.TORQUE).second)
                    else ranges.getValue(ch)
                val axis=if(j==0)54f else 928f
                val align=if(j==0)Paint.Align.RIGHT else Paint.Align.LEFT
                if (j==0 || (j==1 && group[0]!=AplPlayback.Channel.POWER && group[0]!=AplPlayback.Channel.TORQUE && range!=ranges.getValue(group[0]))) {
                    text(c,range.second.roundToInt().toString(),axis,t+10,10f,color(ch),align)
                    text(c,range.first.roundToInt().toString(),axis,b-2,10f,color(ch),align)
                }
                trace(c,ch,end) { v -> (b-3-(v-range.first)/(range.second-range.first)*(lane-8)).toFloat() }
            }
        }
    }
    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        if(width<=0||height<=0)return
        c.save()
        c.scale(width/960f,height/472f)
        val end=run.indexAt(position)
        val row=run.rows[end]
        text(c,"APL PLAYBACK",27f,34f,16f,white,bold=true)
        text(c,heading,480f,34f,16f,blue,Paint.Align.CENTER)
        text(c,if(playing)"PLAYBACK" else if(position>=run.durationMs)"COMPLETE" else "PAUSED",
            928f,34f,15f,blue,Paint.Align.RIGHT)
        val active=AplPlayback.Channel.values().filter { it in channels }
        val standard=channels==defaultChannels
        val xs=floatArrayOf(61f,237f,413f,589f,789f)
        active.forEachIndexed { i,ch ->
            val yy=58f+(i/5)*35f
            text(c,ch.label.uppercase(Locale.US),xs[i%5],yy,12f,color(ch))
            text(c,value(ch,row),xs[i%5],yy+19f,18f,white)
        }
        if(standard) standardPlot(c,end) else alternatePlot(c,end,active,if(active.size>5)126f else 91f)
        val cursor=x(run.firstMs+position)
        if(position<run.durationMs) line(c,cursor,87f,cursor,359f,0xffeeeeee.toInt(),1.3f)
        rect(c,61f,390f,920f,393f,0xff29333d.toInt(),1.5f)
        rect(c,61f,390f,cursor,393f,blue,1.5f)
        val label=if(playing)"PAUSE" else if(position>=run.durationMs)"REPLAY" else "PLAY"
        text(c,label,61f,410f,12f,blue)
        val rate=speeds[speedIndex].toString().removeSuffix(".0")
        text(c,String.format(Locale.US,"%.1f / %.1f sec · %s×",position/1000.0,run.durationMs/1000.0,rate),
            480f,410f,13f,white,Paint.Align.CENTER,bold=true)
        text(c,"BACK",920f,410f,12f,blue,Paint.Align.RIGHT)
        rect(c,11f,428f,65f,461f,0xff33383e.toInt(),17f,true)
        rect(c,895f,428f,948f,461f,0xff33383e.toInt(),17f,true)
        rect(c,76f,430f,885f,460f,0xff16171a.toInt(),15f)
        val fraction=position/run.durationMs.coerceAtLeast(1L).toDouble()
        val thumb=(88+fraction*785).toFloat()
        paint.style=Paint.Style.FILL;paint.color=white;c.drawCircle(thumb,445f,12f,paint)
        // Replay and skip-to-end icons: paths, not font-dependent glyphs.
        paint.style=Paint.Style.STROKE;paint.color=white;paint.strokeWidth=2f
        c.drawArc(31f,437f,47f,453f,-105f,285f,false,paint)
        line(c,31f,437f,31f,444f,white,2f);line(c,31f,437f,38f,437f,white,2f)
        line(c,913f,437f,924f,445f,white,2f);line(c,924f,445f,913f,453f,white,2f)
        line(c,913f,453f,913f,437f,white,2f);line(c,928f,437f,928f,453f,white,2f)
        if(showFocus&&!choosing) {
            val bounds=when(focus){
                0->floatArrayOf(54f,396f,120f,416f);1->floatArrayOf(380f,395f,580f,416f)
                2->floatArrayOf(878f,395f,928f,416f);3->floatArrayOf(10f,427f,66f,462f)
                4->floatArrayOf(75f,428f,886f,462f);5->floatArrayOf(894f,427f,949f,462f)
                else->floatArrayOf(20f,15f,165f,41f)
            }
            rect(c,bounds[0],bounds[1],bounds[2],bounds[3],if(focus==AplPlaybackNavigation.SCRUB)white else blue,6f,true)
        }
        if(choosing) drawOptions(c)
        c.restore()
    }
    private fun optionLabel(i:Int):String = when(i) {
        in 0..9 -> AplPlayback.Channel.values()[i].let { (if(it in channels)"✓ " else "")+it.label }
        10->"Restore default"
        11->"Peak markers: "+if(peaks)"ON" else "OFF"
        else->"DONE"
    }
    private fun drawOptions(c:Canvas) {
        rect(c,0f,0f,960f,472f,0xc0000000.toInt())
        rect(c,210f,64f,750f,405f,0xff20252c.toInt(),10f)
        text(c,"PLAYBACK PIDs",480f,94f,18f,white,Paint.Align.CENTER,bold=true)
        for(i in 0..12){
            val col=i%3;val r=i/3;val l=225f+col*174f;val t=109f+r*55f
            rect(c,l,t,l+162f,t+46f,if(i==option)0xff395573.toInt() else 0xff282e36.toInt(),5f)
            text(c,optionLabel(i),l+81f,t+28f,13f,white,Paint.Align.CENTER)
        }
    }
    override fun onTouchEvent(event:MotionEvent):Boolean {
        if(width<=0||height<=0)return false
        val px=event.x*960f/width;val py=event.y*472f/height
        if(event.action==MotionEvent.ACTION_DOWN){
            if(!choosing&&py in 426f..464f&&px in 76f..885f){
                scrubbing=true;focus=4;seek(((px-88f)/785f*run.durationMs).toLong())
            }
            return true
        }
        if(event.action==MotionEvent.ACTION_MOVE&&scrubbing&&!choosing){
            seek(((px-88f)/785f*run.durationMs).toLong());return true
        }
        if(event.action==MotionEvent.ACTION_CANCEL){scrubbing=false;return true}
        if(event.action==MotionEvent.ACTION_UP){
            if(scrubbing){scrubbing=false;invalidate();return true}
            if(choosing){
                if(px in 225f..735f&&py in 109f..384f){
                    val i=((py-109f)/55).toInt()*3+((px-225f)/174).toInt()
                    if(i in 0..12){option=i;select()}
                }
            }else{
                val target=when{
                    py<45f&&px<190f->6
                    py in 396f..421f&&px<180f->0
                    py in 396f..421f&&px in 340f..620f->1
                    py in 396f..421f&&px>850f->2
                    py in 426f..464f&&px<76f->3
                    py in 426f..464f&&px>885f->5
                    else->-1
                }
                if(target>=0){focus=target;select()}
            }
            performClick();return true
        }
        return true
    }
    override fun performClick():Boolean { super.performClick();return true }
}
