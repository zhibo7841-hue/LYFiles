/*
 * Copyright (c) 2020 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.file

import android.content.Context
import android.os.Build
import android.text.format.Formatter
import java.text.NumberFormat
import me.zhanghai.android.files.R
import me.zhanghai.android.files.util.getQuantityString

@JvmInline
value class FileSize(val value: Long) {

    /* @see android.text.format.Formatter#formatBytes(Resources, long, int) */
    val isHumanReadableInBytes: Boolean
        get() = value <= 900

    fun formatInBytes(context: Context): String =
        context.getQuantityString(R.plurals.size_in_bytes_format, value.toInt(), value)

    fun formatRate(context: Context): String {
        // Mirror Android Formatter's promotion threshold and its change to SI units in O.
        val base = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) 1000 else 1024
        val units = arrayOf("B/s", "KB/s", "MB/s", "GB/s")
        var scaled = value.toDouble()
        var unit = 0
        while (scaled > 900 && unit < units.lastIndex) {
            scaled /= base
            ++unit
        }
        @Suppress("DEPRECATION")
        val number = NumberFormat.getNumberInstance(context.resources.configuration.locale).apply {
            isGroupingUsed = false
            maximumFractionDigits = if (unit == 0) 0 else 2
            minimumFractionDigits = maximumFractionDigits
        }
        return number.format(scaled) + " " + units[unit]
    }

    fun formatHumanReadable(context: Context): String =
        Formatter.formatFileSize(context, value)
}

fun Long.asFileSize(): FileSize = FileSize(this)
