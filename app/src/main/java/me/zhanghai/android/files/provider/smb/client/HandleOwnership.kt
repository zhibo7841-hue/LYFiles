package me.zhanghai.android.files.provider.smb.client

import java.io.Closeable

/** The caller owns this handle until its new owner has been constructed successfully. */
internal inline fun <H : Closeable, T> H.transferTo(block: (H) -> T): T =
    try {
        block(this)
    } catch (failure: Throwable) {
        try {
            close()
        } catch (closing: Throwable) {
            if (closing !== failure) failure.addSuppressed(closing)
        }
        throw failure
    }
