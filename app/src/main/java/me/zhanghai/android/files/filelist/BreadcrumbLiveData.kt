/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import java8.nio.file.Path
import me.zhanghai.android.files.navigation.NavigationRootMapLiveData
import me.zhanghai.android.files.provider.smb.SmbPath
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.storage.SmbServer
import me.zhanghai.android.files.util.valueCompat

class BreadcrumbLiveData(
    private val trailLiveData: LiveData<TrailData>
) : MediatorLiveData<BreadcrumbData>() {
    init {
        addSource(trailLiveData) { loadValue() }
        addSource(NavigationRootMapLiveData) { loadValue() }
    }

    private fun loadValue() {
        val navigationRootMap = NavigationRootMapLiveData.valueCompat
        val trailData = trailLiveData.valueCompat
        val paths = mutableListOf<Path>()
        val nameProducers = mutableListOf<(Context) -> String>()
        var selectedIndex = trailData.currentIndex
        val current = trailData.currentPath
        val savedServer = if (current is SmbPath) {
            Settings.STORAGES.valueCompat.filterIsInstance<SmbServer>()
                .filter { it.authority == current.authority && current.startsWith(it.path) }
                .maxByOrNull { it.path.nameCount }
        } else null
        for (path in trailData.trail) {
            if (path is SmbPath) {
                paths.add(path)
                nameProducers.add {
                    if (path.parent != null) path.name
                    else savedServer?.customName?.takeIf(String::isNotBlank)
                        ?: path.authority.toUriAuthority().copy(userInfo = null).toString()
                }
                continue
            }
            val navigationRoot = navigationRootMap[path]
            val itemCount = nameProducers.size
            if (navigationRoot != null && selectedIndex >= itemCount) {
                selectedIndex -= itemCount
                paths.clear()
                paths.add(navigationRoot.path)
                nameProducers.clear()
                nameProducers.add { navigationRoot.getName(it) }
            } else {
                paths.add(path)
                nameProducers.add { path.name }
            }
        }
        value = BreadcrumbData(paths, nameProducers, selectedIndex)
    }
}
