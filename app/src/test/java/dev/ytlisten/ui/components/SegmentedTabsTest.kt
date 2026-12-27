package dev.ytlisten.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class SegmentedTabsTest {
    @Test
    fun keepsOneRowWhenTheLabelsAndGapsFit() {
        val widths = listOf(54, 74, 65, 105)

        assertEquals(listOf(0..3), segmentRows(widths, available = 307, gap = 3))
        assertEquals(listOf(0..1, 2..3), segmentRows(widths, available = 288, gap = 3))
    }

    @Test
    fun canReflowWhenTheBadgeGetsWider() {
        assertEquals(listOf(0..3), segmentRows(listOf(54, 70, 68, 86), available = 288, gap = 3))
        assertEquals(listOf(0..1, 2..3), segmentRows(listOf(54, 70, 68, 98), available = 288, gap = 3))
    }

    @Test
    fun leavesAnOversizeLabelItsOwnRowAndKeepsEveryTabInOrder() {
        val widths = listOf(170, 170, 80, 305)

        assertEquals(listOf(0..0, 1..2, 3..3), segmentRows(widths, available = 288, gap = 3))
    }
}
