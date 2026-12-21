package com.aatorque.stats

import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class StatusIconManagerTest {
    private class FakeMotion : StatusIconMotion {
        data class Task(val kind: String, val view: ImageView?, val duration: Long, val end: () -> Unit)
        val tasks = mutableListOf<Task>()
        override fun fade(view: ImageView, alpha: Float, duration: Long, done: () -> Unit) {
            tasks += Task(if (alpha == 0f) "out" else "in", view, duration) {
                view.alpha = alpha
                done()
            }
        }
        override fun slide(view: ImageView, x: Float, y: Float, done: () -> Unit) {
            tasks += Task("slide", view, 300L) {
                view.translationX = x
                view.translationY = y
                done()
            }
        }
        override fun afterHidden(container: FrameLayout, done: () -> Unit) {
            tasks += Task("frame", null, 0L, done)
        }
        override fun cancel(view: ImageView) {
            tasks.removeAll { it.view === view }
        }
        fun finish(kind: String) {
            val task = tasks.first { it.kind == kind }
            tasks.remove(task)
            task.end()
        }
        fun kinds() = tasks.map { it.kind }
    }

    private val context = RuntimeEnvironment.getApplication()
    private val container = FrameLayout(context)
    private val views = List(3) { ImageView(context).also { container.addView(it) } }
    private val motion = FakeMotion()
    private val manager = StatusIconManager(container, views, motion)
    private val step = 40f * context.resources.displayMetrics.density

    private fun update(vararg keys: String) = manager.update(keys.map {
        StatusIconManager.Item(it, android.R.drawable.ic_dialog_info, null, 1f, it)
    })
    private fun firstThree() {
        update("1", "2", "3", "4")
        repeat(3) { motion.finish("in") }
        assertEquals(emptyList<String>(), motion.kinds())
    }

    @Test fun fadeThenHiddenFrameThenSlideThenFill() {
        firstThree()
        update("2", "3", "4")
        assertEquals(listOf("out"), motion.kinds())
        assertEquals(1000L, motion.tasks.single().duration)
        assertEquals(step, views[1].translationX, 0f)
        motion.finish("out")
        assertEquals(View.GONE, views[0].visibility)
        assertEquals(0f, views[0].alpha, 0f)
        assertEquals(listOf("frame"), motion.kinds())
        motion.finish("frame")
        assertEquals(listOf("slide", "slide"), motion.kinds())
        motion.finish("slide")
        assertEquals(listOf("slide"), motion.kinds())
        motion.finish("slide")
        assertEquals(0f, views[1].translationX, 0f)
        assertEquals(step, views[2].translationX, 0f)
        assertEquals(0f, views[2].translationY, 0f)
        assertEquals(listOf("in"), motion.kinds())
        motion.finish("in")
        assertTrue(manager.isVisible("4"))
    }

    @Test fun departureDuringFadeMustAlsoHideBeforeAnySlide() {
        firstThree()
        update("2", "3", "4")
        update("3", "4")
        motion.finish("out")
        motion.finish("frame")
        assertEquals(listOf("out"), motion.kinds())
        assertEquals(View.VISIBLE, views[1].visibility)
        motion.finish("out")
        assertEquals(View.GONE, views[1].visibility)
        assertEquals(listOf("frame"), motion.kinds())
        motion.finish("frame")
        assertEquals(listOf("slide"), motion.kinds())
        motion.finish("slide")
        assertEquals(listOf("in"), motion.kinds())
    }

    @Test fun returningIconLosesOldSlotAndRejoinsAtTail() {
        firstThree()
        update("2", "3")
        update("3")
        update("3", "2")
        motion.finish("out")
        motion.finish("frame")
        assertEquals(listOf("out"), motion.kinds())
        motion.finish("out")
        motion.finish("frame")
        assertEquals(listOf("slide"), motion.kinds())
        motion.finish("slide")
        motion.finish("in")
        assertEquals(0f, views[2].translationY, 0f)
        assertTrue(manager.isVisible("2"))
    }

    @Test fun closeDuringHiddenFrameDoesNotRestartAnimation() {
        firstThree()
        update("2", "3", "4")
        motion.finish("out")
        manager.close()
        motion.finish("frame")
        assertTrue(motion.tasks.isEmpty())
        assertTrue(views.all { it.visibility == View.GONE })
    }
}
