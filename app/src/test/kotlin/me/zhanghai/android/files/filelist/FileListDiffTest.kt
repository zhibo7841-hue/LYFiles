package me.zhanghai.android.files.filelist

import androidx.recyclerview.widget.ListUpdateCallback
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.provider.common.EncryptedFileAttributes
import me.zhanghai.android.files.provider.linux.LinuxFileKey
import me.zhanghai.android.files.ui.ListDiffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
import java.text.Collator

class FileListDiffTest {
    private val updates = mock(ListUpdateCallback::class.java)
    private val differ = ListDiffer(updates, FileListAdapter.ITEM_CALLBACK)
    private val paths = mutableMapOf<String, Path>()

    // Each scan returns fresh attribute objects and fresh, value-equal provider keys.
    private class Attributes(
        private val length: Long = 16,
        private val modified: Long = 10,
        private val key: Any? = LinuxFileKey(1, 2),
        private val directory: Boolean = false,
        private val link: Boolean = false,
        private val encrypted: Boolean = false
    ) : BasicFileAttributes, EncryptedFileAttributes {
        override fun size() = length
        override fun lastModifiedTime(): FileTime = FileTime.fromMillis(modified)
        override fun lastAccessTime(): FileTime = lastModifiedTime()
        override fun creationTime(): FileTime = lastModifiedTime()
        override fun fileKey() = key
        override fun isDirectory() = directory
        override fun isSymbolicLink() = link
        override fun isRegularFile() = !directory && !link
        override fun isOther() = false
        override fun isEncrypted() = encrypted
    }

    private fun file(name: String, attributes: Attributes = Attributes()) = FileItem(
        paths.getOrPut(name) { mock(Path::class.java) },
        Collator.getInstance().getCollationKey(name), attributes, null, null, false,
        MimeType("audio/mpeg")
    )

    private fun startWith(vararg files: FileItem) {
        differ.list = files.toList()
        clearInvocations(updates)
    }

    private fun expectRowChanged(index: Int) {
        verify(updates).onChanged(index, 1, null)
        verifyNoMoreInteractions(updates)
        clearInvocations(updates)
    }

    @Test
    fun identicalMetadataOnRescanDoesNotRebind() {
        startWith(file("known-key"), file("no-key", Attributes(key = null)))
        differ.list = listOf(file("known-key"), file("no-key", Attributes(key = null)))
        verifyNoInteractions(updates)
    }

    @Test
    fun samePathDifferentSizeRebindsOnlyThatRow() {
        startWith(file("a"), file("b"))
        differ.list = listOf(file("a"), file("b", Attributes(length = 32)))
        expectRowChanged(1)
    }

    @Test
    fun samePathDifferentModifiedTimeRebindsOnlyThatRow() {
        startWith(file("a"), file("b"))
        differ.list = listOf(file("a", Attributes(modified = 20)), file("b"))
        expectRowChanged(0)
    }

    @Test
    fun samePathReplacementOrLossOfAvailableKeyRebinds() {
        startWith(file("a"))
        for (key in listOf(LinuxFileKey(1, 3), null, LinuxFileKey(1, 2))) {
            differ.list = listOf(file("a", Attributes(key = key)))
            expectRowChanged(0)
        }
    }

    @Test
    fun displayChangesIncludingBrokenLinkRebind() {
        val regular = file("a")
        val broken = file("a", Attributes(link = true)).copy(symbolicLinkTarget = "target")
        for ((before, after) in listOf(
            regular to regular.copy(isHidden = true),
            regular to regular.copy(mimeType = MimeType("audio/flac")),
            regular to file("a", Attributes(directory = true)),
            regular to file("a", Attributes(encrypted = true)),
            regular to regular.copy(attributesNoFollowLinks = Attributes(link = true)),
            broken to broken.copy(symbolicLinkTarget = "moved"),
            broken to broken.copy(symbolicLinkTargetAttributes = Attributes())
        )) {
            startWith(before)
            differ.list = listOf(after)
            expectRowChanged(0)
        }
    }

    @Test
    fun insertRemoveAndRenameUseStructuralNotifications() {
        startWith(file("anchor"))
        differ.list = listOf(file("anchor"), file("old"))
        verify(updates).onInserted(1, 1)
        verifyNoMoreInteractions(updates)
        clearInvocations(updates)

        differ.list = listOf(file("anchor"), file("new"))
        verify(updates).onRemoved(1, 1)
        verify(updates).onInserted(1, 1)
        verifyNoMoreInteractions(updates)
        clearInvocations(updates)

        differ.list = listOf(file("anchor"))
        verify(updates).onRemoved(1, 1)
        verifyNoMoreInteractions(updates)
    }

    @Test
    fun differentlySortedSnapshotsMoveItemsWithoutContentRebinds() {
        val a = file("a", Attributes(length = 1))
        val b = file("b", Attributes(length = 2))
        val options = FileSortOptions(
            FileSortOptions.By.SIZE, FileSortOptions.Order.DESCENDING, false
        )
        startWith(a, b)
        differ.list = listOf(a, b).sortedWith(options.createComparator())
        assertEquals(listOf(b, a), differ.list)
        // Either direction is a valid move for two adjacent rows.
        verify(updates).onMoved(anyInt(), anyInt())
        verifyNoMoreInteractions(updates)
    }

    @Test
    fun selectionFollowsPathsAcrossRefreshAndReorder() {
        val selected = fileItemSetOf(file("a"), file("c"))
        startWith(file("a"), file("b"), file("c"))
        differ.list = listOf(file("b"), file("c"), file("a", Attributes(length = 99)))
        assertEquals(listOf(false, true, true), differ.list.map { it in selected })
        assertFalse(file("renamed") in selected)
    }

    @Test
    fun growingTransferRebindsOnlyOnNewSize() {
        startWith(file("left"), file("copy", Attributes(length = 0)), file("right"))
        for (size in listOf(1024L, 2048L, 4_294_967_296L)) {
            fun scan() = listOf(file("left"), file("copy", Attributes(length = size)), file("right"))
            differ.list = scan()
            expectRowChanged(1)
            differ.list = scan()
            verifyNoInteractions(updates)
        }
    }
}
