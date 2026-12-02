package me.zhanghai.android.files.filelist

import androidx.annotation.IdRes
import me.zhanghai.android.files.R

enum class GridDensity(
    @param:IdRes val menuId: Int, val columnWidthDp: Int, val iconSizeDp: Int, val insetDp: Int
) {
    COMFORTABLE(R.id.action_density_comfortable, 180, 88, 10),
    STANDARD(R.id.action_density_standard, 120, 68, 8),
    COMPACT(R.id.action_density_compact, 96, 60, 6);

    fun spanCount(availableWidthDp: Int): Int {
        // Keep the original two-column grid on smaller phones if the caption has room.
        val minimum = if (this == COMFORTABLE && availableWidthDp >= 320) 2 else 1
        return (availableWidthDp / columnWidthDp).coerceAtLeast(minimum)
    }
}
