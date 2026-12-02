package me.zhanghai.android.files.provider.smb.client

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.system.Os
import android.system.OsConstants
import me.zhanghai.android.files.app.application
import java.io.File

/** SMBJ encodes this value in the same outgoing nonce in both the header and the cipher. */
internal object SmbClientNonce {
    private val range by lazy { SmbNonceRange(application) }
    @JvmStatic fun next(): Long = range.next()
}

/** Reserve before use. An interrupted process abandons the remainder of its committed range. */
internal class SmbNonceRange(context: Context) {
    private val store = Store(context)
    private var last = 0L
    private var limit = 0L

    @Synchronized fun next(): Long {
        if (last == limit) {
            val db = store.writableDatabase
            db.beginTransaction()
            val start: Long
            val end: Long
            try {
                start = db.compileStatement("SELECT reserved FROM nonce_state WHERE id = 1").use {
                    it.simpleQueryForLong()
                }
                end = reservationEnd(start, limit)
                db.compileStatement("UPDATE nonce_state SET reserved = ? WHERE id = 1").use {
                    it.bindLong(1, end)
                    check(it.executeUpdateDelete() == 1)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            last = start
            limit = end
        }
        return ++last
    }

    companion object {
        internal fun reservationEnd(start: Long, previousLimit: Long): Long {
            // A live process may still hold traffic keys from an earlier reservation.
            check(start >= previousLimit) { "SMB nonce reservation moved backwards" }
            check(start < Long.MAX_VALUE) { "SMB nonce range exhausted" }
            return start + minOf(1048576L, Long.MAX_VALUE - start)
        }
    }

    private class Store(context: Context) : SQLiteOpenHelper(context,
        File(context.noBackupFilesDir, "smb-outbound-nonce.db").absolutePath, null, 2,
        { throw IllegalStateException("Corrupt SMB nonce database") }) {
        private val marker = File(context.noBackupFilesDir, "smb-outbound-nonce.initialized")

        private fun markInitialized() {
            check(marker.createNewFile()) { "Refusing to recreate SMB nonce state" }
            val directory = Os.open(marker.parent, OsConstants.O_RDONLY, 0)
            try { Os.fsync(directory) } finally { Os.close(directory) }
        }
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
        }
        override fun onCreate(db: SQLiteDatabase) {
            markInitialized()
            db.execSQL("CREATE TABLE nonce_state(id INTEGER PRIMARY KEY CHECK(id=1), reserved INTEGER NOT NULL CHECK(reserved>=0))")
            db.execSQL("INSERT INTO nonce_state VALUES(1, 0)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            check(oldVersion == 1 && newVersion == 2) { "Unknown SMB nonce state version" }
            db.compileStatement("SELECT reserved FROM nonce_state WHERE id=1").use {
                check(it.simpleQueryForLong() >= 0)
            }
            markInitialized()
        }
        override fun onOpen(db: SQLiteDatabase) {
            check(marker.isFile) { "Missing SMB nonce initialization marker" }
        }
    }
}
