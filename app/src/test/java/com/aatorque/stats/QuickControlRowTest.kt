package com.aatorque.stats

import android.content.Context
import android.view.View
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class QuickControlRowTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test fun toggleHasOneClickTargetAndTracksState() {
        val row = QuickControlRow(context, "Display Speed Limit", toggle = false)
        var presses = 0
        row.setOnClickListener { presses++ }
        assertEquals("Display Speed Limit, Off", row.contentDescription.toString())
        for (index in 0 until row.childCount) {
            assertFalse(row.getChildAt(index).isClickable)
            assertFalse(row.getChildAt(index).isFocusable)
        }
        assertTrue(row.performClick())
        assertEquals(1, presses)
        row.setToggleState(true)
        assertEquals("Display Speed Limit, On", row.contentDescription.toString())
        assertEquals(1, presses)
    }

    @Test fun currentValueHasSeparateRightAlignedText() {
        val row = QuickControlRow(context, "PID Polling", value = "110 ms", submenu = true)
        val label = row.getChildAt(0) as TextView
        val value = row.getChildAt(1) as TextView
        assertEquals("PID Polling", label.text.toString())
        assertEquals("110 ms", value.text.toString())
        assertEquals("PID Polling, 110 ms", row.contentDescription.toString())
        val width = QuickControlsTheme.dp(context, 320)
        row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        row.layout(0, 0, width, row.measuredHeight)
        assertTrue(value.left >= label.right)
        assertTrue(row.getChildAt(2).right <= row.width)
    }
}
