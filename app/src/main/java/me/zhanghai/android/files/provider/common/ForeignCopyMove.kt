/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.file.AtomicMoveNotSupportedException
import java8.nio.file.CopyOption
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.LinkOption
import java8.nio.file.NoSuchFileException
import java8.nio.file.Path
import java8.nio.file.StandardCopyOption
import java8.nio.file.StandardOpenOption
import java8.nio.file.attribute.BasicFileAttributeView
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import me.zhanghai.android.files.provider.smb.SmbFileAttributes
import me.zhanghai.android.files.provider.smb.SmbPath
import me.zhanghai.android.files.provider.smb.client.FileByteChannel
import me.zhanghai.android.files.provider.smb.client.SmbDownload
import java.io.Closeable
import java.io.IOException

internal object ForeignCopyMove {
    @Throws(IOException::class)
    fun copy(
        source: Path, target: Path, vararg options: CopyOption, bufferSize: Int = DEFAULT_BUFFER_SIZE,
        smbUploadDepth: Int = 0, smbDownloadDepth: Int = 0, smbDownloadBlock: Int = DEFAULT_BUFFER_SIZE
    ) {
        val copyOptions = options.toCopyOptions()
        if (copyOptions.atomicMove) {
            throw UnsupportedOperationException(StandardCopyOption.ATOMIC_MOVE.toString())
        }
        val linkOptions = if (copyOptions.noFollowLinks) {
            arrayOf(LinkOption.NOFOLLOW_LINKS)
        } else {
            emptyArray()
        }
        val sourceAttributes = source.readAttributes(BasicFileAttributes::class.java, *linkOptions)
        if (!(sourceAttributes.isRegularFile || sourceAttributes.isDirectory
                || sourceAttributes.isSymbolicLink)) {
            throw IOException("Cannot copy special file to foreign provider")
        }
        val smallUpload = smbUploadDepth > 0 && sourceAttributes.isRegularFile &&
            sourceAttributes.size() in 0..bufferSize.toLong()
        if (!smallUpload && !copyOptions.replaceExisting && target.exists(LinkOption.NOFOLLOW_LINKS)) {
            throw FileAlreadyExistsException(source.toString(), target.toString(), null)
        }
        when {
            sourceAttributes.isRegularFile && smbDownloadDepth > 0 && sourceAttributes.size() > smbDownloadBlock ->
                copySmbDownload(source, target, sourceAttributes.size(), linkOptions, copyOptions,
                    smbDownloadBlock, smbDownloadDepth)
            sourceAttributes.isRegularFile -> {
                if (copyOptions.replaceExisting) {
                    target.deleteIfExists()
                }
                val openOptions = if (copyOptions.noFollowLinks) {
                    arrayOf(LinkOption.NOFOLLOW_LINKS)
                } else {
                    emptyArray()
                }
                val input = try {
                    source.newInputStream(*openOptions)
                } catch (e: IOException) {
                    if (smallUpload && !copyOptions.replaceExisting && target.exists(LinkOption.NOFOLLOW_LINKS)) {
                        throw FileAlreadyExistsException(source.toString(), target.toString(), null)
                    }
                    throw e
                }
                input.use { inputStream ->
                    if (smbUploadDepth > 0 && sourceAttributes.size() > bufferSize) {
                        val channel = target.newByteChannel(
                            StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE
                        )
                        target.copyIntoNewTarget(channel) {
                            (channel as FileByteChannel).uploadFrom(inputStream, bufferSize,
                                smbUploadDepth, copyOptions.progressIntervalMillis, copyOptions.progressListener)
                        }
                    } else {
                        val output = try {
                            target.newOutputStream(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
                        } catch (e: java8.nio.file.FileSystemException) {
                            // Some servers report access denied for an existing directory.
                            if (smallUpload && !copyOptions.replaceExisting &&
                                (e is FileAlreadyExistsException || target.exists(LinkOption.NOFOLLOW_LINKS))) {
                                throw FileAlreadyExistsException(source.toString(), target.toString(), null)
                            }
                            throw e
                        }
                        target.copyIntoNewTarget(output) {
                            val bytes = if (smallUpload) sourceAttributes.size().toInt().coerceAtLeast(DEFAULT_BUFFER_SIZE) else bufferSize
                            inputStream.copyTo(output, bytes, copyOptions.progressIntervalMillis,
                                copyOptions.progressListener)
                        }
                    }
                }
            }
            sourceAttributes.isDirectory -> {
                if (copyOptions.replaceExisting) {
                    target.deleteIfExists()
                }
                target.createDirectory()
                copyOptions.progressListener?.invoke(sourceAttributes.size())
            }
            sourceAttributes.isSymbolicLink -> {
                val sourceTarget = source.readSymbolicLink()
                try {
                    // Might throw UnsupportedOperationException, so we cannot delete beforehand.
                    target.createSymbolicLink(sourceTarget)
                } catch (e: FileAlreadyExistsException) {
                    if (!copyOptions.replaceExisting) {
                        throw e
                    }
                    target.deleteIfExists()
                    target.createSymbolicLink(sourceTarget)
                }
                copyOptions.progressListener?.invoke(sourceAttributes.size())
            }
            else -> throw AssertionError()
        }
        preserveTimes(target, sourceAttributes, copyOptions)
    }

    internal fun tryCopySmallDownload(source: SmbPath, target: Path, limit: Int, options: CopyOptions): Boolean {
        if (!options.noFollowLinks || options.atomicMove || options.replaceExisting ||
            target.exists(LinkOption.NOFOLLOW_LINKS)) return false
        val channel = try {
            source.newByteChannel(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS) as FileByteChannel
        } catch (_: IsDirectoryException) {
            return false
        }
        val attributes = channel.use {
            val attrs = SmbFileAttributes.from(it.readFileInformation(), source)
            if (!attrs.isRegularFile || attrs.size() !in 0..limit.toLong()) return false
            val output = target.newOutputStream(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
            target.copyIntoNewTarget(output) {
                it.newInputStream().copyTo(output, DEFAULT_BUFFER_SIZE, options.progressIntervalMillis, options.progressListener)
            }
            attrs
        }
        preserveTimes(target, attributes, options)
        return true
    }

    private fun preserveTimes(target: Path, sourceAttributes: BasicFileAttributes, copyOptions: CopyOptions) {
        // We don't take error when copying attribute fatal, so errors will only be logged from
        // now on.
        val targetAttributeView = target.getFileAttributeView(BasicFileAttributeView::class.java)!!
        val lastModifiedTime = sourceAttributes.lastModifiedTime()
            .takeIf { it != FileTime::class.EPOCH }
        val lastAccessTime = if (copyOptions.copyAttributes) {
            sourceAttributes.lastAccessTime().takeIf { it != FileTime::class.EPOCH }
        } else {
            null
        }
        val creationTime = if (copyOptions.copyAttributes) {
            sourceAttributes.creationTime().takeIf { it != FileTime::class.EPOCH }
        } else {
            null
        }
        try {
            targetAttributeView.setTimes(lastModifiedTime, lastAccessTime, creationTime)
        } catch (e: IOException) {
            e.printStackTrace()
        } catch (e: UnsupportedOperationException) {
            e.printStackTrace()
        }
    }

    private fun copySmbDownload(
        source: Path, target: Path, size: Long, linkOptions: Array<LinkOption>, options: CopyOptions,
        blockSize: Int, depth: Int
    ) = SmbDownload.withWindow(depth) { window ->
        if (options.replaceExisting) target.deleteIfExists()
        source.newByteChannel(StandardOpenOption.READ, *linkOptions).use { channel ->
            val output = target.newOutputStream(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
            fun targetKey() = target.readAttributes(BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                .takeIf { it.isRegularFile }?.fileKey()
            var createdKey: Any? = null
            try {
                output.use {
                    // Without a known identity the copy can proceed, but cleanup cannot safely unlink it.
                    createdKey = try { targetKey() } catch (_: IOException) { null }
                    (channel as FileByteChannel).downloadTo(window, output, size, blockSize,
                        options.progressIntervalMillis, options.progressListener)
                }
            } catch (failure: Throwable) {
                try {
                    if (createdKey != null && createdKey == targetKey()) {
                        target.deleteIfExists()
                    }
                } catch (_: NoSuchFileException) {
                    // The partial target has already been removed.
                } catch (cleanup: Exception) {
                    if (cleanup !== failure) failure.addSuppressed(cleanup)
                }
                throw failure
            }
            // Local output is complete and closed. A subsequent source close error still propagates.
        }
    }

    private inline fun Path.copyIntoNewTarget(resource: Closeable, copy: () -> Unit) {
        var copied = false
        try {
            resource.use {
                copy()
                copied = true
            }
        } catch (failure: Throwable) {
            // A failed close after a completed copy must leave the target in place.
            if (!copied) {
                try {
                    deleteIfExists()
                } catch (cleanup: Exception) {
                    if (cleanup !== failure) failure.addSuppressed(cleanup)
                }
            }
            throw failure
        }
    }

    @Throws(IOException::class)
    fun move(source: Path, target: Path, vararg options: CopyOption) {
        val copyOptions = options.toCopyOptions()
        if (copyOptions.atomicMove) {
            throw AtomicMoveNotSupportedException(
                source.toString(), target.toString(),
                "Cannot move file atomically to foreign provider"
            )
        }
        val optionsForCopy = if (copyOptions.copyAttributes && copyOptions.noFollowLinks) {
            options
        } else {
            CopyOptions(
                copyOptions.replaceExisting, true, false, true, copyOptions.progressIntervalMillis,
                copyOptions.progressListener
            ).toArray()
        }
        copy(source, target, *optionsForCopy)
        try {
            source.delete()
        } catch (e: IOException) {
            if (e !is NoSuchFileException) {
                try {
                    target.delete()
                } catch (e2: IOException) {
                    e.addSuppressed(e2)
                } catch (e2: UnsupportedOperationException) {
                    e.addSuppressed(e2)
                }
            }
            throw e
        } catch (e: UnsupportedOperationException) {
            try {
                target.delete()
            } catch (e2: IOException) {
                e.addSuppressed(e2)
            } catch (e2: UnsupportedOperationException) {
                e.addSuppressed(e2)
            }
            throw e
        }
    }
}
