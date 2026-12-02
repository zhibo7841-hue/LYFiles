package me.zhanghai.android.files.filelist

import org.junit.Assert.assertEquals
import org.junit.Test

class GridDensityTest {
    @Test
    fun phoneAndWiderPanesFitMoreColumns() {
        assertEquals(listOf(2, 3, 4), GridDensity.entries.map { it.spanCount(412) })
        assertEquals(listOf(4, 6, 8), GridDensity.entries.map { it.spanCount(800) })
    }

    @Test
    fun narrowingThePanePreservesBothCompactActionTargets() {
        assertEquals(4, GridDensity.COMPACT.spanCount(384))
        assertEquals(3, GridDensity.COMPACT.spanCount(383))
        assertEquals(1, GridDensity.COMPACT.spanCount(160))
        assertEquals(listOf(1, 1, 1), GridDensity.entries.map { it.spanCount(0) })
    }
}
