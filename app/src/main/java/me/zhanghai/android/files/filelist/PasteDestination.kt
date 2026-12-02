package me.zhanghai.android.files.filelist

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import android.provider.DocumentsContract.Document
import com.hierynomus.msdtyp.AccessMask
import java8.nio.file.Files
import java8.nio.file.Path
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.provider.content.isContentPath
import me.zhanghai.android.files.provider.document.DocumentFileAttributes
import me.zhanghai.android.files.provider.document.DocumentPath
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.provider.smb.SmbPath
import me.zhanghai.android.files.provider.smb.client.Client
import me.zhanghai.android.files.provider.smb.client.ClientException
import java.io.IOException

/** Called off the UI thread while a paste is pending. Never creates a probe file. */
internal fun Path.canPasteChildren(needsFiles: Boolean, needsDirectories: Boolean): Boolean =
    try {
        when {
            fileSystem.isReadOnly || isContentPath -> false
            isLinuxPath -> Files.isWritable(this) && Files.isExecutable(this)
            this is DocumentPath -> {
                val granted = application.checkUriPermission(
                    treeUri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                ) == PackageManager.PERMISSION_GRANTED
                granted && readAttributes(DocumentFileAttributes::class.java).flags() and
                    Document.FLAG_DIR_SUPPORTS_CREATE != 0
            }
            this is SmbPath -> {
                if (sharePath == null) {
                    false
                } else {
                    val access = buildSet {
                        if (needsFiles) add(AccessMask.FILE_ADD_FILE)
                        if (needsDirectories) add(AccessMask.FILE_ADD_SUBDIRECTORY)
                    }
                    Client.checkAccess(this, access, false)
                    true
                }
            }
            // Some network providers can only report write permissions when creating the child.
            else -> true
        }
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    } catch (_: ClientException) {
        false
    }
