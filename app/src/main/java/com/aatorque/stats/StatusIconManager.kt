package com.aatorque.stats

import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView

/** Animation boundary is injectable for deterministic sequencing tests. */
internal interface StatusIconMotion {
    fun fade(view: ImageView, alpha: Float, duration: Long, done: () -> Unit)
    fun slide(view: ImageView, x: Float, y: Float, done: () -> Unit)
    fun afterHidden(container: FrameLayout, done: () -> Unit)
    fun cancel(view: ImageView)
}

private object AndroidStatusIconMotion : StatusIconMotion {
    override fun fade(view: ImageView, alpha: Float, duration: Long, done: () -> Unit) {
        view.animate().alpha(alpha).setDuration(duration).withEndAction { done() }.start()
    }
    override fun slide(view: ImageView, x: Float, y: Float, done: () -> Unit) {
        view.animate().translationX(x).translationY(y).setDuration(300L).withEndAction { done() }.start()
    }
    override fun afterHidden(container: FrameLayout, done: () -> Unit) {
        // The first callback can run before traversal. Allow a full frame with the
        // departing views hidden before any surviving view starts to move.
        container.postOnAnimation { container.postOnAnimation { done() } }
    }
    override fun cancel(view: ImageView) {
        view.animate().withEndAction(null).cancel()
    }
}

/** Main-thread FIFO. Eligibility and animation ownership are independent of gauge refresh. */
internal class StatusIconManager(private val container: FrameLayout, private val views: List<ImageView>,
                                 private val motion: StatusIconMotion = AndroidStatusIconMotion) {
    data class Item(val key: String, val drawable: Int, val color: Int?, val alpha: Float, val description: String)
    private val queue = mutableListOf<String>()
    private val shown = linkedMapOf<String, ImageView>()
    private val retired = mutableSetOf<String>()
    private var latest = emptyMap<String, Item>()
    private var transitioning = false
    private var closed = false
    private val step = 40f * container.resources.displayMetrics.density

    init {
        // Keep every Icon Manager asset in a square fit-center viewport. This
        // protects the main-screen icons from any parent aspect-ratio changes.
        views.forEach {
            it.scaleType = ImageView.ScaleType.FIT_CENTER
            it.adjustViewBounds = true
        }
    }
    private fun x(index: Int) = (index % 2) * step
    private fun y(index: Int) = (index / 2) * step

    fun isDisplayed(key: String) = shown.containsKey(key) && latest.containsKey(key)
    fun isVisible(key: String): Boolean = isDisplayed(key) && key !in retired &&
        shown[key]?.let { it.visibility == View.VISIBLE && it.alpha > 0f } == true

    fun update(items: List<Item>) {
        if (closed) return
        latest = items.associateBy { it.key }
        // A key that becomes ineligible loses its slot even if it returns during a transition.
        shown.keys.filterTo(retired) { it !in latest }
        queue.retainAll(latest.keys)
        items.forEach { if (it.key !in queue) queue.add(it.key) }
        if (!transitioning) reconcile()
    }
    private fun style(view: ImageView, item: Item) {
        if (view.tag != item.drawable) {
            view.setImageResource(item.drawable)
            view.tag = item.drawable
        }
        if (item.color == null) view.clearColorFilter() else view.setColorFilter(item.color)
        view.contentDescription = item.description
        view.alpha = item.alpha
    }
    private fun reconcile() {
        if (closed || transitioning) return
        val target = queue.take(3)
        val departing = shown.keys.filter { it !in target || it in retired }
        if (departing.isNotEmpty()) {
            transitioning = true
            var pending = departing.size
            departing.forEach { key ->
                val view = shown.getValue(key)
                motion.fade(view, 0f, 1000L) {
                    if (!closed) {
                        view.alpha = 0f
                        view.visibility = View.GONE
                        shown.remove(key)
                        retired.remove(key)
                        if (--pending == 0) motion.afterHidden(container) {
                            if (!closed) {
                                // Eligibility may have changed during the fade. Never
                                // slide over a newly departing view that is still visible.
                                transitioning = false
                                reconcile()
                            }
                        }
                    }
                }
            }
        } else {
            val survivors = shown.keys.toList()
            if (survivors.any { key ->
                    val index = target.indexOf(key)
                    val view = shown.getValue(key)
                    view.translationX != x(index) || view.translationY != y(index)
                }) {
                transitioning = true
                slide(target)
            } else fill()
        }
    }
    private fun slide(target: List<String>) {
        if (closed) return
        val moving = shown.keys.filter { key ->
            val index = target.indexOf(key)
            val view = shown.getValue(key)
            index >= 0 && (view.translationX != x(index) || view.translationY != y(index))
        }
        if (moving.isEmpty()) { transitioning = false; reconcile(); return }
        var pending = moving.size
        moving.forEach { key ->
            val index = target.indexOf(key)
            motion.slide(shown.getValue(key), x(index), y(index)) {
                if (!closed && --pending == 0) {
                    transitioning = false
                    reconcile()
                }
            }
        }
    }
    private fun fill() {
        val target = queue.take(3)
        val entering = target.filter { it !in shown }
        container.visibility = if (target.isEmpty()) View.GONE else View.VISIBLE
        shown.forEach { (key, view) -> latest[key]?.let { style(view, it) } }
        if (entering.isEmpty()) return
        transitioning = true
        var pending = entering.size
        entering.forEach { key ->
            val view = views.first { it !in shown.values }
            val index = target.indexOf(key)
            val item = latest.getValue(key)
            shown[key] = view
            style(view, item)
            view.translationX = x(index)
            view.translationY = y(index)
            view.alpha = 0f
            view.visibility = View.VISIBLE
            motion.fade(view, item.alpha, 300L) {
                if (!closed && --pending == 0) {
                    transitioning = false
                    reconcile()
                }
            }
        }
    }
    fun close() {
        closed = true
        views.forEach { motion.cancel(it); it.visibility = View.GONE }
        shown.clear()
        queue.clear()
        retired.clear()
    }
}
