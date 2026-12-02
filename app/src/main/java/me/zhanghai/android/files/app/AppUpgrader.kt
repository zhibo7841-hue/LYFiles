/*
 * Copyright (c) 2020 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.app

import android.content.SharedPreferences
import androidx.core.content.edit
import me.zhanghai.android.files.BuildConfig

private const val KEY_LY_FILES_VERSION_CODE = "ly_files_version_code"

fun upgradeApp() {
    recordAppVersion(defaultSharedPreferences, BuildConfig.VERSION_CODE)
}

internal fun recordAppVersion(preferences: SharedPreferences, versionCode: Int) {
    // LY Files starts at schema 1. Its preferences already use the current storage formats.
    val previousVersionCode = preferences.getInt(KEY_LY_FILES_VERSION_CODE, 0)
    if (previousVersionCode >= versionCode) return
    preferences.edit { putInt(KEY_LY_FILES_VERSION_CODE, versionCode) }
}
