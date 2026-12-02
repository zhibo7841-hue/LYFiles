/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.os.Handler
import android.os.Looper
import android.os.AsyncTask
import java8.nio.file.DirectoryIteratorException
import java8.nio.file.Path
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.loadFileItem
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.provider.smb.SmbPath
import me.zhanghai.android.files.util.CloseableLiveData
import me.zhanghai.android.files.util.Failure
import me.zhanghai.android.files.util.Loading
import me.zhanghai.android.files.util.Stateful
import me.zhanghai.android.files.util.Success
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future

class FileListLiveData(private val path: Path) : CloseableLiveData<Stateful<List<FileItem>>>() {
    private var future: Future<Unit>? = null

    private val observer: PathObserver

    private val mainHandler = Handler(Looper.getMainLooper())
    private var closed = false
    private var readAgain = false
    private var isChangedWhileInactive = false

    init {
        loadValue()
        observer = PathObserver(path) { onChangeObserved() }
    }

    fun loadValue() = requestRead(showLoading = true)

    private fun requestRead(showLoading: Boolean) {
        if (closed) return
        val previous = value?.value
        if ((showLoading || previous == null) && value !is Loading) value = Loading(previous)
        if (future != null) {
            readAgain = true
            return
        }
        future = (AsyncTask.THREAD_POOL_EXECUTOR as ExecutorService).submit<Unit> {
            val value = try {
                path.newDirectoryStream().use { directoryStream ->
                    val fileList = mutableListOf<FileItem>()
                    val names = if (path is SmbPath) DirectoryNameCollator() else null
                    for (path in directoryStream) {
                        try {
                            fileList.add(if (names != null) path.loadFileItem(names.key(path.name)) else path.loadFileItem())
                        } catch (e: DirectoryIteratorException) {
                            // TODO: Ignoring such a file can be misleading and we need to support
                            //  files without information.
                            e.printStackTrace()
                        } catch (e: IOException) {
                            e.printStackTrace()
                        }
                    }
                    Success(fileList as List<FileItem>)
                }
            } catch (e: Exception) {
                Failure(previous, e)
            }
            mainHandler.post {
                if (closed) return@post
                future = null
                this.value = value
                if (readAgain) {
                    readAgain = false
                    onChangeObserved()
                }
            }
        }
    }

    private fun onChangeObserved() {
        if (hasActiveObservers()) {
            requestRead(showLoading = false)
        } else {
            isChangedWhileInactive = true
        }
    }

    override fun onActive() {
        if (isChangedWhileInactive) {
            requestRead(showLoading = false)
            isChangedWhileInactive = false
        }
    }

    override fun close() {
        closed = true
        observer.close()
        future?.cancel(true)
    }
}
