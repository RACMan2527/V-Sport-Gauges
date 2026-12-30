package com.github.anastr.speedviewlib.components

import org.junit.Assert.assertEquals
import org.junit.Test

class SectionTest {
    @Test fun constructorPreservesRangeColorWidthAndStyle() {
        val section = Section(0.25f, 0.75f, 0xff123456.toInt(), 8f, Style.ROUND)
        assertEquals(0.25f, section.startOffset, 0f)
        assertEquals(0.75f, section.endOffset, 0f)
        assertEquals(0xff123456.toInt(), section.color)
        assertEquals(8f, section.width, 0f)
        assertEquals(Style.ROUND, section.style)
        assertEquals(0f, section.padding, 0f)
    }

    @Test fun offsetUpdatesPreserveTheOtherBoundary() {
        val section = Section(0f, 1f, 0xffabcdef.toInt())
        section.startOffset = 0.2f
        assertEquals(1f, section.endOffset, 0f)
        section.endOffset = 0.8f
        assertEquals(0.2f, section.startOffset, 0f)
        assertEquals(0.8f, section.endOffset, 0f)
        section.setStartEndOffset(0.1f, 0.9f)
        assertEquals(0.1f, section.startOffset, 0f)
        assertEquals(0.9f, section.endOffset, 0f)
    }

    @Test fun copyPreservesValuesAndIsIndependent() {
        val original = Section(0.1f, 0.9f, 0xff123456.toInt(), 5f, Style.ROUND)
        original.padding = 2f
        val copy = Section(original)
        assertEquals(original.startOffset, copy.startOffset, 0f)
        assertEquals(original.endOffset, copy.endOffset, 0f)
        assertEquals(original.color, copy.color)
        assertEquals(original.width, copy.width, 0f)
        assertEquals(original.style, copy.style)
        assertEquals(original.padding, copy.padding, 0f)
        copy.width = 10f
        copy.setStartEndOffset(0.3f, 0.6f)
        assertEquals(5f, original.width, 0f)
        assertEquals(0.1f, original.startOffset, 0f)
        assertEquals(0.9f, original.endOffset, 0f)
    }
}
