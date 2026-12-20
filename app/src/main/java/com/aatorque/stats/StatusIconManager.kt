package com.aatorque.stats

import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView

/** Main-thread FIFO. Eligibility and animation ownership are independent of gauge refresh. */
internal class StatusIconManager(private val container: FrameLayout, private val views: List<ImageView>) {
    data class Item(val key: String, val drawable: Int, val color: Int?, val alpha: Float, val description: String)
    private val queue = mutableListOf<String>()
    private val shown = linkedMapOf<String, ImageView>()
    private var latest = emptyMap<String, Item>()
    private var transitioning = false
    private var closed = false
    private val step = 40f * container.resources.displayMetrics.density
    private fun x(index: Int) = (index % 2) * step
    private fun y(index: Int) = (index / 2) * step

    fun isDisplayed(key: String) = shown.containsKey(key) && latest.containsKey(key)
    fun update(items: List<Item>) {
        if (closed) return
        latest = items.associateBy { it.key }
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
        val departing = shown.keys.filter { it !in target }
        if (departing.isNotEmpty()) {
            transitioning = true
            var pending = departing.size
            departing.forEach { key ->
                val view = shown.getValue(key)
                view.animate().alpha(0f).setDuration(1000L).withEndAction {
                    if (!closed) {
                        view.visibility = View.GONE
                        shown.remove(key)
                        if (--pending == 0) slide()
                    }
                }.start()
            }
        } else {
            val survivors = shown.keys.toList()
            if (survivors.any { key ->
                    val index = target.indexOf(key)
                    val view = shown.getValue(key)
                    view.translationX != x(index) || view.translationY != y(index)
                }) {
                transitioning = true
                slide()
            } else fill()
        }
    }
    private fun slide() {
        if (closed) return
        val target = queue.take(3)
        val moving = shown.keys.filter { it in target }
        if (moving.isEmpty()) { transitioning = false; reconcile(); return }
        var pending = moving.size
        moving.forEach { key ->
            val index = target.indexOf(key)
            shown.getValue(key).animate().translationX(x(index)).translationY(y(index))
                .setDuration(300L).withEndAction {
                    if (!closed && --pending == 0) {
                        transitioning = false
                        reconcile()
                    }
                }.start()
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
            view.animate().alpha(item.alpha).setDuration(300L).withEndAction {
                if (!closed && --pending == 0) {
                    transitioning = false
                    reconcile()
                }
            }.start()
        }
    }
    fun close() {
        closed = true
        views.forEach { it.animate().withEndAction(null).cancel(); it.visibility = View.GONE }
        shown.clear()
        queue.clear()
    }
}
