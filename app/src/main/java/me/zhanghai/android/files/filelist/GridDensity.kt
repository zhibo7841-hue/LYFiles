package me.zhanghai.android.files.filelist

import androidx.annotation.IdRes
import me.zhanghai.android.files.R
import kotlin.math.roundToInt

enum class GridDensity(
    @param:IdRes val menuId: Int,
    private val phoneColumns: Int,
    private val columnWidthDp: Int,
    val iconSizeDp: Int,
    val insetDp: Int
) {
    COMFORTABLE(R.id.action_density_comfortable, 3, 120, 72, 8),
    STANDARD(R.id.action_density_standard, 4, 96, 56, 6),
    COMPACT(R.id.action_density_compact, 5, 80, 44, 4);

    val appMarkSizeDp: Int get() = (iconSizeDp * 0.4f).roundToInt()
    val directoryMarkSizeDp: Int get() = (iconSizeDp * 0.32f).roundToInt()
    val selectionBadgeSizeDp: Int get() = (iconSizeDp * 0.35f).roundToInt().coerceIn(18, 22)

    fun spanCount(availableWidthDp: Int): Int {
        // Narrow panes shed one column at a time. At 320 dp the smallest cell is 64 dp.
        val phoneWidth = availableWidthDp.coerceIn(0, 320)
        val phoneCount = phoneWidth * phoneColumns / 320
        return maxOf(1, phoneCount, availableWidthDp / columnWidthDp)
    }
}
