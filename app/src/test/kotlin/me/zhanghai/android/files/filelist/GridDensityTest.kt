package me.zhanghai.android.files.filelist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class GridDensityTest {
    @Test
    fun portraitPanesUseThreeFourAndFiveColumns() {
        for (width in 320..479) {
            assertEquals("width=$width", listOf(3, 4, 5), spans(width))
        }
    }

    @Test
    fun splitScreenAndLandscapeUseTheAvailablePane() {
        assertEquals(listOf(1, 1, 1), spans(0))
        assertEquals(listOf(1, 2, 2), spans(160))
        assertEquals(listOf(2, 3, 4), spans(319))
        assertEquals(listOf(4, 5, 6), spans(480))
        assertEquals(listOf(6, 8, 10), spans(800))
    }

    @Test
    fun resizingChangesOneColumnAtATimeAndKeepsUsableCells() {
        for (density in GridDensity.entries) {
            for (width in 48..1600) {
                val columns = density.spanCount(width)
                assertTrue(columns - density.spanCount(width - 1) in 0..1)
                val cellWidth = width / columns
                assertTrue(cellWidth >= 48)
                if (width >= 120) {
                    assertTrue(cellWidth >= density.iconSizeDp + 2 * density.insetDp)
                }
            }
        }
    }

    @Test
    fun folderMarksScaleWithEachPreviewAndPreservePreferenceOrder() {
        assertEquals(
            listOf("COMFORTABLE", "STANDARD", "COMPACT"), GridDensity.entries.map { it.name }
        )
        assertEquals(listOf(72, 56, 44), GridDensity.entries.map { it.iconSizeDp })
        assertEquals(listOf(29, 22, 18), GridDensity.entries.map { it.appMarkSizeDp })
        assertEquals(listOf(23, 18, 14), GridDensity.entries.map { it.directoryMarkSizeDp })
    }

    @Test
    fun selectionBadgeAtTheCellEdgeClearsBothCentredFolderMarks() {
        for (width in 320..479) {
            for (density in GridDensity.entries) {
                assertTrue("width=$width density=$density", density.badgeClearancePx(width, 1f) >= 3)
            }
        }
        assertEquals(listOf(12, 6, 3), GridDensity.entries.map { it.badgeClearancePx(320, 1f) })
        // A high-density phone pane exercises fractional scaling and integer pixel rounding.
        assertEquals(listOf(76, 47, 34), GridDensity.entries.map { it.badgeClearancePx(1096, 2.625f) })
    }

    private fun spans(width: Int) = GridDensity.entries.map { it.spanCount(width) }

    private fun GridDensity.badgeClearancePx(paneWidthPx: Int, scale: Float): Int {
        val cellWidth = paneWidthPx / spanCount((paneWidthPx / scale).toInt())
        val markSize = (maxOf(appMarkSizeDp, directoryMarkSizeDp) * scale).roundToInt()
        val markEnd = (cellWidth + markSize + 1) / 2
        val badgeStart = cellWidth - (insetDp * scale).roundToInt() / 2 -
            (selectionBadgeSizeDp * scale).roundToInt()
        return badgeStart - markEnd
    }
}
