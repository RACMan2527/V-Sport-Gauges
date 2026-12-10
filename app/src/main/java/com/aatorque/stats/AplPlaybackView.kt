package com.aatorque.stats

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.roundToInt

/** Full dashboard playback. UI-only clock and immutable CSV; no Torque or recording writes. */
internal class AplPlaybackView(context: Context, private val run: AplPlayback.Run,
                               private val title: String, private val stationary: () -> Boolean,
                               private val close: () -> Unit) : LinearLayout(context) {
    private val handler = Handler(Looper.getMainLooper())
    private val speeds = doubleArrayOf(0.5, 1.0, 2.0)
    private var speedIndex = 1
    private var position = 0L
    private var anchorPosition = 0L
    private var anchorClock = SystemClock.elapsedRealtime()
    private var playing = true
    private var selected = 0
    private var choosing = false
    private val channels = linkedSetOf(AplPlayback.Channel.POWER, AplPlayback.Channel.TORQUE,
        AplPlayback.Channel.RPM, AplPlayback.Channel.SPEED, AplPlayback.Channel.GEAR)
    private val buttons = mutableListOf<TextView>()
    private val graph = Plot(context)
    private val controls = LinearLayout(context).apply { orientation = HORIZONTAL }
    private val tick = object : Runnable {
        override fun run() {
            if (!stationary()) { close(); return }
            if (playing) {
                position = AplPlayback.elapsed(anchorPosition, anchorClock, SystemClock.elapsedRealtime(),
                    speeds[speedIndex], run.durationMs)
                if (position == run.durationMs) { playing = false; updateControls() }
                graph.invalidate()
            }
            handler.postDelayed(this, if (playing) 40L else 250L)
        }
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(Color.rgb(7, 9, 12))
        isClickable = true
        val dp = resources.displayMetrics.density
        setPadding((8*dp).toInt(), (4*dp).toInt(), (8*dp).toInt(), (4*dp).toInt())
        addView(graph, LayoutParams(-1, 0, 1f))
        addView(controls, LayoutParams(-1, -2))
        rebuildControls()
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

    fun rotate(direction: Int) {
        selected = QuickMenuNavigation.rotate(selected, direction, buttons.size)
        updateControls()
    }
    fun select() { buttons.getOrNull(selected)?.performClick() }
    fun back() {
        if (choosing) { choosing = false; selected = 0; rebuildControls(); graph.invalidate() } else close()
    }

    private fun syncClock() {
        if (playing) position = AplPlayback.elapsed(anchorPosition, anchorClock,
            SystemClock.elapsedRealtime(), speeds[speedIndex], run.durationMs)
        anchorPosition = position
        anchorClock = SystemClock.elapsedRealtime()
    }
    private fun seek(value: Long) {
        position = value.coerceIn(0L, run.durationMs)
        anchorPosition = position
        anchorClock = SystemClock.elapsedRealtime()
        playing = false
        graph.invalidate()
        updateControls()
    }
    private fun togglePlay() {
        syncClock()
        if (position >= run.durationMs) {
            position = 0L
            anchorPosition = 0L
            playing = true
        } else playing = !playing
        anchorClock = SystemClock.elapsedRealtime()
        graph.invalidate()
        updateControls()
    }
    private fun labels(): List<String> = if (choosing) {
        AplPlayback.Channel.values().map { (if (it in channels) "✓ " else "") + it.label } + "DONE"
    } else listOf(if (playing) "PAUSE" else if (position >= run.durationMs) "REPLAY" else "PLAY",
        "−1s", "+1s", String.format(Locale.US, "%s×", speeds[speedIndex].toString().removeSuffix(".0")),
        "PIDs", "BACK")

    private fun rebuildControls() {
        controls.removeAllViews()
        buttons.clear()
        // Two rows for individual channel selection, one row for transport controls.
        controls.orientation = if (choosing) VERTICAL else HORIZONTAL
        val labels = labels()
        val rows = if (choosing) labels.chunked(6) else listOf(labels)
        var index = 0
        rows.forEach { labelsInRow ->
            val row = if (choosing) LinearLayout(context).apply {
                orientation = HORIZONTAL
                controls.addView(this, LayoutParams(-1, -2))
            } else controls
            labelsInRow.forEach { label ->
                val i = index++
                val button = TextView(context).apply {
                    text = label
                    textSize = if (choosing) 13f else 16f
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    val p = (6 * resources.displayMetrics.density).toInt()
                    setPadding(2, p, 2, p)
                    isClickable = true
                    setOnClickListener { selected = i; activate(i) }
                }
                row.addView(button, LayoutParams(0, -2, 1f).apply { marginEnd = 2 })
                buttons.add(button)
            }
        }
        selected = selected.coerceIn(0, buttons.lastIndex)
        updateControls()
    }
    private fun updateControls() {
        val labels = labels()
        buttons.forEachIndexed { i, v ->
            v.text = labels[i]
            v.setBackgroundColor(if (i == selected) 0xff395573.toInt() else 0xff252b33.toInt())
        }
    }
    private fun activate(i: Int) {
        if (choosing) {
            val channel = AplPlayback.Channel.values().getOrNull(i)
            if (channel == null) { choosing = false; selected = 0; rebuildControls(); graph.invalidate() }
            else {
                if (channel in channels) { if (channels.size > 1) channels.remove(channel) }
                else channels.add(channel)
                graph.invalidate()
                updateControls()
            }
            return
        }
        when (i) {
            0 -> togglePlay()
            1 -> seek(position - 1000L)
            2 -> seek(position + 1000L)
            3 -> { syncClock(); speedIndex = (speedIndex + 1) % speeds.size; updateControls() }
            4 -> { syncClock(); playing = false; choosing = true; selected = 0; rebuildControls(); graph.invalidate() }
            5 -> close()
        }
    }

    private inner class Plot(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ranges = AplPlayback.Channel.values().associateWith(run::range)
        private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int,
                         align: Paint.Align = Paint.Align.LEFT) {
            paint.style = Paint.Style.FILL; paint.color = color; paint.textSize = size; paint.textAlign = align
            c.drawText(s, x, y, paint)
        }
        private fun line(c: Canvas, x: Float, y: Float, x2: Float, y2: Float, color: Int, stroke: Float = 1f) {
            paint.style = Paint.Style.STROKE; paint.color = color; paint.strokeWidth = stroke
            c.drawLine(x, y, x2, y2, paint)
        }
        override fun onDraw(c: Canvas) {
            super.onDraw(c)
            if (width <= 0 || height <= 0) return
            // Adapt to the measured AA viewport, not phone screen dimensions.
            val w = width.toFloat(); val h = height.toFloat()
            val font = (minOf(w / 58f, h / 22f)).coerceAtLeast(9f)
            val blue = 0xff8dbce8.toInt(); val gray = 0xffaab4bf.toInt(); val grid = 0xff27313b.toInt()
            val end = run.indexAt(position)
            val row = run.rows[end]
            val status = if (playing) "PLAYBACK" else if (position >= run.durationMs) "COMPLETE" else "PAUSED"
            text(c, "APL PLAYBACK", 4f, font, font, Color.WHITE)
            text(c, title, w/2, font, font, blue, Paint.Align.CENTER)
            text(c, "$status  ${String.format(Locale.US, "%.1f / %.1f s", position/1000.0, run.durationMs/1000.0)}",
                w-4, font, font, Color.WHITE, Paint.Align.RIGHT)
            val active = AplPlayback.Channel.values().filter { it in channels }
            val legendsPerRow = minOf(5, active.size)
            val legendRows = (active.size + legendsPerRow - 1) / legendsPerRow
            active.forEachIndexed { i, ch ->
                val col = i % legendsPerRow; val r = i / legendsPerRow
                val left = 4f + col * (w-8f)/legendsPerRow
                val reading = row.readings[ch]
                val label = ch.label + " " + ch.display(reading?.value) + ch.unit.let { if (it.isEmpty()) "" else " $it" } +
                    if (reading?.cached == true) "*" else ""
                text(c, label, left, font * (2.2f + r*1.3f), font*.85f, ch.color)
            }
            val left = font*3.7f; val right = w-font*3.7f
            val top = font*(2.8f + (legendRows-1)*1.3f); val bottom = h-font*1.5f
            if (right <= left || bottom <= top) return
            val span = run.durationMs.coerceAtLeast(1L).toDouble()
            fun x(t: Long) = left + ((t-run.firstMs)/span*(right-left)).toFloat()
            val groups = listOf(listOf(AplPlayback.Channel.POWER, AplPlayback.Channel.TORQUE),
                listOf(AplPlayback.Channel.RPM, AplPlayback.Channel.SPEED),
                listOf(AplPlayback.Channel.PEDAL, AplPlayback.Channel.THROTTLE, AplPlayback.Channel.LOAD),
                listOf(AplPlayback.Channel.TIMING, AplPlayback.Channel.OIL),
                listOf(AplPlayback.Channel.GEAR)).map { group -> group.filter { it in channels } }.filter { it.isNotEmpty() }
            val lane = (bottom-top)/groups.size
            val ticks = 6
            for (i in 0..ticks) {
                val t = run.firstMs + (run.durationMs*i/ticks)
                val px = x(t)
                line(c,px,top,px,bottom,grid)
                text(c, String.format(Locale.US,"%+.1f",t/1000.0),px,h-font*.2f,font*.68f,gray,Paint.Align.CENTER)
            }
            if (0L in run.firstMs..run.lastMs) {
                val tx = x(0)
                line(c,tx,top,tx,bottom,blue,1.5f)
                text(c,"TRIGGER",tx+3,top+font*.72f,font*.65f,blue)
            }
            groups.forEachIndexed { gi, group ->
                val y0 = top + gi*lane
                val y1 = y0 + lane
                line(c,left,y1,right,y1,grid)
                group.forEachIndexed { ci, ch ->
                    // HP/TQ share engineering scale; other channels retain independent, fixed ranges.
                    val range = if (ch == AplPlayback.Channel.POWER || ch == AplPlayback.Channel.TORQUE)
                        minOf(ranges.getValue(AplPlayback.Channel.POWER).first,ranges.getValue(AplPlayback.Channel.TORQUE).first) to
                        maxOf(ranges.getValue(AplPlayback.Channel.POWER).second,ranges.getValue(AplPlayback.Channel.TORQUE).second)
                        else ranges.getValue(ch)
                    fun y(v: Double) = y1 - ((v-range.first)/(range.second-range.first)*(lane-font*.45f)).toFloat() - font*.2f
                    val ax = if (ci == 0) left-3 else right+3
                    val align = if (ci == 0) Paint.Align.RIGHT else Paint.Align.LEFT
                    // Percent channels share the same range; avoid duplicated axis labels.
                    if (ci == 0 || (ci == 1 && group[0] != AplPlayback.Channel.POWER && group[0] != AplPlayback.Channel.TORQUE && range != ranges.getValue(group[0]))) {
                        text(c,range.second.roundToInt().toString(),ax,y0+font*.75f,font*.68f,ch.color,align)
                        text(c,range.first.roundToInt().toString(),ax,y1-2,font*.68f,ch.color,align)
                    }
                    var previous: Pair<Float,Float>? = null
                    var peak: Pair<Float,Float>? = null
                    var max = Double.NEGATIVE_INFINITY
                    for (i in 0..end) {
                        val sample = run.rows[i]
                        val reading = sample.readings[ch]
                        if (reading == null) { previous = null; continue }
                        val xx = x(sample.relativeMs); val yy = y(reading.value)
                        val strokeColor = if (reading.cached) (ch.color and 0x00ffffff) or 0xb0000000.toInt() else ch.color
                        previous?.let { (px,py) ->
                            if (ch == AplPlayback.Channel.GEAR) {
                                line(c,px,py,xx,py,strokeColor,2.4f)
                                line(c,xx,py,xx,yy,strokeColor,2.4f)
                            } else line(c,px,py,xx,yy,strokeColor,2.4f)
                        }
                        previous = xx to yy
                        if (!reading.cached && reading.value > max) { max=reading.value; peak=xx to yy }
                    }
                    if (ch != AplPlayback.Channel.GEAR) peak?.let { (px,py) ->
                        paint.style=Paint.Style.FILL; paint.color=ch.color
                        val p=Path().apply { moveTo(px,py-5); lineTo(px-4,py-11); lineTo(px+4,py-11); close() }
                        c.drawPath(p,paint)
                    }
                }
            }
            val cursor=x(run.firstMs+position)
            line(c,cursor,top,cursor,bottom,0xffeeeeee.toInt(),1.4f)
        }
    }
}
