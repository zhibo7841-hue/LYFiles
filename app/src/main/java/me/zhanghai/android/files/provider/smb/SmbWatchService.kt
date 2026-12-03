/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.smb

import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileNotifyAction
import com.hierynomus.mssmb2.SMB2CompletionFilter
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.mssmb2.messages.SMB2ChangeNotifyResponse
import com.hierynomus.smbj.share.Directory
import java8.nio.file.ClosedWatchServiceException
import java8.nio.file.Path
import java8.nio.file.StandardWatchEventKinds
import java8.nio.file.WatchEvent
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.common.AbstractWatchService
import me.zhanghai.android.files.provider.smb.client.Client
import me.zhanghai.android.files.provider.smb.client.ClientException
import me.zhanghai.android.files.provider.smb.client.transferTo
import me.zhanghai.android.files.util.closeSafe
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger

// @see https://docs.microsoft.com/en-us/openspecs/windows_protocols/ms-smb2/05869c32-39f0-4726-afc9-671b76ae5ca7
internal class SmbWatchService(
    private val openDirectory: (SmbPath) -> Directory = { Client.openDirectoryForChangeNotification(it) }
) : AbstractWatchService<SmbWatchKey>() {
    private var acceptingRegistrations = true
    private val notifiers = mutableMapOf<SmbPath, Notifier>()

    @Throws(IOException::class)
    fun register(
        path: SmbPath,
        kinds: Array<WatchEvent.Kind<*>>,
        vararg modifiers: WatchEvent.Modifier
    ): SmbWatchKey {
        val kindSet = mutableSetOf<WatchEvent.Kind<*>>()
        for (kind in kinds) {
            when (kind) {
                StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_DELETE,
                StandardWatchEventKinds.ENTRY_MODIFY -> kindSet += kind
                // Ignored.
                StandardWatchEventKinds.OVERFLOW -> {}
                else -> throw UnsupportedOperationException(kind.name())
            }
        }
        for (modifier in modifiers) {
            throw UnsupportedOperationException(modifier.name())
        }
        synchronized(notifiers) {
            if (!acceptingRegistrations) throw ClosedWatchServiceException()
            var notifier = notifiers[path]
            if (notifier != null && notifier.isWatching) {
                notifier.kinds = kindSet
            } else {
                notifier = Notifier(this, path, kindSet)
                notifiers[path] = notifier
                notifier.start()
            }
            return notifier.key
        }
    }

    private fun removeNotifier(notifier: Notifier) {
        synchronized(notifiers) {
            val path = notifier.key.watchable()
            if (notifiers[path] === notifier) notifiers -= path
        }
    }

    override fun cancel(key: SmbWatchKey) {
        val notifier = synchronized(notifiers) {
            val path = key.watchable()
            notifiers[path]?.takeIf { it.key === key }?.also { notifiers -= path }
        } ?: return
        key.setInvalid()
        notifier.stopWatching()
        try {
            notifier.join()
        } catch (_: InterruptedException) {
            // The notifier already owns its CLOSE and still finishes after this caller leaves.
            Thread.currentThread().interrupt()
        }
    }

    @Throws(IOException::class)
    override fun onClose() {
        // Don't keep synchronized on notifiers, or we may get a deadlock when joining.
        val notifiers = synchronized(notifiers) {
            acceptingRegistrations = false
            notifiers.values.toList().also { notifiers.clear() }
        }
        var exception: IOException? = null
        notifiers.forEach { it.stopWatching() }
        for (notifier in notifiers) {
            try {
                notifier.join()
            } catch (e: InterruptedException) {
                val newException = InterruptedIOException().apply { initCause(e) }
                if (exception == null) {
                    exception = newException
                } else {
                    exception.addSuppressed(newException)
                }
            }
        }
        exception?.let {
            Thread.currentThread().interrupt()
            throw it
        }
    }

    private class Notifier @Throws(IOException::class) constructor(
        private val watchService: SmbWatchService,
        path: SmbPath,
        @Volatile
        var kinds: Set<WatchEvent.Kind<*>>
    ) : Thread("SmbWatchService.Notifier-${id.getAndIncrement()}") {
        val key = SmbWatchKey(watchService, path)

        private enum class Phase { WATCHING, STOP_REQUESTED, CLOSING }
        private val phaseLock = Any()
        @Volatile private var phase = Phase.WATCHING
        val isWatching: Boolean get() = phase == Phase.WATCHING

        private val directory: Directory

        @Volatile
        private var future: Future<SMB2ChangeNotifyResponse>

        init {
            isDaemon = true
            try {
                directory = watchService.openDirectory(path)
                future = directory.transferTo {
                    Client.requestDirectoryChangeNotification(it, COMPLETION_FILTER)
                }
            } catch (e: ClientException) {
                throw e.toIOException(path.toString())
            }
        }

        fun stopWatching() {
            synchronized(phaseLock) {
                if (!isWatching) return
                phase = Phase.STOP_REQUESTED
                interrupt()
            }
        }

        override fun run() {
            var failure: Exception? = null
            try {
                while (isWatching) {
                    val response = future.get()
                    if (!isWatching) break
                    when (response.header.statusCode) {
                        NtStatus.STATUS_NOTIFY_ENUM_DIR.value ->
                            key.addEvent(StandardWatchEventKinds.OVERFLOW, null)
                        NtStatus.STATUS_SUCCESS.value -> {
                            if (FileSystemProviders.overflowWatchEvents) {
                                key.addEvent(StandardWatchEventKinds.OVERFLOW, null)
                            } else {
                                for (fileNotifyInfo in response.fileNotifyInfoList) {
                                    val kind = fileNotifyInfo.action.toEventKind()
                                    if (kind !in kinds) {
                                        continue
                                    }
                                    val name = key.watchable().fileSystem
                                        .getPath(fileNotifyInfo.fileName)
                                    key.addEvent(kind, name)
                                }
                            }
                        }
                        else ->
                            throw SMBApiException(
                                response.header, "Change notify failed for ${key.watchable()}"
                            )
                    }
                    if (isWatching) {
                        future = Client.requestDirectoryChangeNotification(directory, COMPLETION_FILTER)
                    }
                }
            } catch (e: Exception) {
                failure = e
            } finally {
                val requested = synchronized(phaseLock) {
                    val stopping = phase == Phase.STOP_REQUESTED
                    phase = Phase.CLOSING
                    stopping
                }
                // The notifier's own wake-up must not interrupt its handle CLOSE. stopWatching()
                // cannot interrupt again after the phase transition. Preserve the flag on exit.
                val restoreInterrupt = requested && Thread.interrupted()
                try {
                    try {
                        key.setInvalid()
                        if (!requested && failure != null
                            && failure !is InterruptedException && failure !is InterruptedIOException) {
                            failure.printStackTrace()
                            key.signal()
                        }
                    } finally {
                        // A local cancellation cannot confirm the remote watch ended. Close its directory once.
                        directory.closeSafe()
                    }
                } finally {
                    if (restoreInterrupt) Thread.currentThread().interrupt()
                    watchService.removeNotifier(this)
                }
            }
        }

        private fun FileNotifyAction.toEventKind(): WatchEvent.Kind<Path> =
            when (this) {
                FileNotifyAction.FILE_ACTION_ADDED, FileNotifyAction.FILE_ACTION_RENAMED_NEW_NAME ->
                    StandardWatchEventKinds.ENTRY_CREATE
                FileNotifyAction.FILE_ACTION_REMOVED,
                FileNotifyAction.FILE_ACTION_RENAMED_OLD_NAME ->
                    StandardWatchEventKinds.ENTRY_DELETE
                FileNotifyAction.FILE_ACTION_MODIFIED -> StandardWatchEventKinds.ENTRY_MODIFY
                else -> throw AssertionError(this)
            }

        companion object {
            private val COMPLETION_FILTER = setOf(
                SMB2CompletionFilter.FILE_NOTIFY_CHANGE_FILE_NAME,
                SMB2CompletionFilter.FILE_NOTIFY_CHANGE_DIR_NAME,
                SMB2CompletionFilter.FILE_NOTIFY_CHANGE_ATTRIBUTES,
                SMB2CompletionFilter.FILE_NOTIFY_CHANGE_SIZE,
                SMB2CompletionFilter.FILE_NOTIFY_CHANGE_LAST_WRITE,
                // We don't care about last access time and it might change too frequently.
                //SMB2CompletionFilter.FILE_NOTIFY_CHANGE_LAST_ACCESS,
                SMB2CompletionFilter.FILE_NOTIFY_CHANGE_CREATION,
                SMB2CompletionFilter.FILE_NOTIFY_CHANGE_EA,
                SMB2CompletionFilter.FILE_NOTIFY_CHANGE_SECURITY
            )

            private val id = AtomicInteger()
        }
    }
}
