/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.smb

import me.zhanghai.android.files.provider.common.AbstractWatchKey

internal class SmbWatchKey(
    private val service: SmbWatchService,
    path: SmbPath
) : AbstractWatchKey<SmbWatchKey, SmbPath>(service, path) {
    override fun cancel() {
        // The service joins the notifier, which must acquire the key lock before closing its directory.
        service.cancel(this)
    }
}
