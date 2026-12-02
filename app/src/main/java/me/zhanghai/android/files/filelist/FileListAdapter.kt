/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.text.TextUtils
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import java8.nio.file.Path
import me.zhanghai.android.fastscroll.PopupTextProvider
import me.zhanghai.android.files.R
import me.zhanghai.android.files.coil.AppIconPackageName
import me.zhanghai.android.files.compat.foregroundCompat
import me.zhanghai.android.files.compat.getDrawableCompat
import me.zhanghai.android.files.compat.isSingleLineCompat
import me.zhanghai.android.files.databinding.FileItemGridBinding
import me.zhanghai.android.files.databinding.FileItemListBinding
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.fileSize
import me.zhanghai.android.files.file.formatShort
import me.zhanghai.android.files.file.iconRes
import me.zhanghai.android.files.file.isApk
import me.zhanghai.android.files.navigation.standardDirectoryIcon
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.provider.common.isEncrypted
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.ui.AnimatedListAdapter
import me.zhanghai.android.files.ui.CheckableForegroundLinearLayout
import me.zhanghai.android.files.ui.CheckableItemBackground
import me.zhanghai.android.files.util.dpToDimensionPixelSize
import me.zhanghai.android.files.util.isMaterial3Theme
import me.zhanghai.android.files.util.layoutInflater
import me.zhanghai.android.files.util.valueCompat
import java.util.Locale
import java.util.Objects

class FileListAdapter(
    private val listener: Listener
) : AnimatedListAdapter<FileItem, FileListAdapter.ViewHolder>(ITEM_CALLBACK), PopupTextProvider {
    private var isSearching = false

    var gridDensity = GridDensity.STANDARD
        set(value) {
            if (field == value) return
            field = value
            if (this::_viewType.isInitialized && viewType == FileViewType.GRID) notifyDataSetChanged()
        }

    private lateinit var _viewType: FileViewType
    var viewType: FileViewType
        get() = _viewType
        set(value) {
            _viewType = value
            if (!isSearching) {
                super.replace(list, true)
            }
        }

    private lateinit var _sortOptions: FileSortOptions
    var sortOptions: FileSortOptions
        get() = _sortOptions
        set(value) {
            _sortOptions = value
            if (!isSearching) {
                val sortedList = list.sortedWith(value.createComparator())
                super.replace(sortedList, true)
                rebuildFilePositionMap()
            }
        }

    var pickOptions: PickOptions? = null
        set(value) {
            field = value
            notifyItemRangeChanged(0, itemCount, PAYLOAD_STATE_CHANGED)
        }

    private val selectedFiles = fileItemSetOf()

    private val filePositionMap = mutableMapOf<Path, Int>()

    private lateinit var _nameEllipsize: TextUtils.TruncateAt
    var nameEllipsize: TextUtils.TruncateAt
        get() = _nameEllipsize
        set(value) {
            _nameEllipsize = value
            notifyItemRangeChanged(0, itemCount, PAYLOAD_STATE_CHANGED)
        }

    fun replaceSelectedFiles(files: FileItemSet) {
        val modeChanged = files.isEmpty() != selectedFiles.isEmpty()
        val changedFiles = fileItemSetOf()
        val iterator = selectedFiles.iterator()
        while (iterator.hasNext()) {
            val file = iterator.next()
            if (file !in files) {
                iterator.remove()
                changedFiles.add(file)
            }
        }
        for (file in files) {
            if (file !in selectedFiles) {
                selectedFiles.add(file)
                changedFiles.add(file)
            }
        }
        if (modeChanged && viewType == FileViewType.GRID) {
            notifyItemRangeChanged(0, itemCount, PAYLOAD_STATE_CHANGED)
            return
        }
        for (file in changedFiles) {
            val position = filePositionMap[file.path]
            position?.let { notifyItemChanged(it, PAYLOAD_STATE_CHANGED) }
        }
    }

    private fun selectFile(file: FileItem) {
        if (!isFileSelectable(file)) {
            if (viewType == FileViewType.GRID && file in selectedFiles) listener.selectFile(file, false)
            return
        }
        if (pickOptions != null && selectedFiles.any { !isFileSelectable(it) }) {
            listener.clearSelectedFiles()
        }
        val selected = file in selectedFiles
        val pickOptions = pickOptions
        if (!selected && pickOptions != null && !pickOptions.allowMultiple) {
            listener.clearSelectedFiles()
        }
        listener.selectFile(file, !selected)
    }

    fun selectAllFiles() {
        val files = fileItemSetOf()
        for (index in 0..<itemCount) {
            val file = getItem(index)
            if (isFileSelectable(file)) {
                files.add(file)
            }
        }
        if (selectedFiles.any { !isFileSelectable(it) }) listener.clearSelectedFiles()
        listener.selectFiles(files, true)
    }

    internal fun isFileSelectable(file: FileItem): Boolean {
        val pickOptions = pickOptions ?: return true
        return when (pickOptions.mode) {
            PickOptions.Mode.OPEN_FILE, PickOptions.Mode.CREATE_FILE ->
                !file.attributes.isDirectory &&
                    pickOptions.mimeTypes.any { it.match(file.mimeType) }
            PickOptions.Mode.OPEN_DIRECTORY -> file.attributes.isDirectory
        }
    }

    override fun clear() {
        super.clear()

        rebuildFilePositionMap()
    }

    @Deprecated("", ReplaceWith("replaceListAndSearching(list, searching)"))
    override fun replace(list: List<FileItem>, clear: Boolean) {
        throw UnsupportedOperationException()
    }

    fun replaceListAndIsSearching(list: List<FileItem>, isSearching: Boolean) {
        val clear = this.isSearching != isSearching
        this.isSearching = isSearching
        val sortedList = if (!isSearching) list.sortedWith(sortOptions.createComparator()) else list
        super.replace(sortedList, clear)
        rebuildFilePositionMap()
    }

    private fun rebuildFilePositionMap() {
        filePositionMap.clear()
        for (index in 0..<itemCount) {
            val file = getItem(index)
            filePositionMap[file.path] = index
        }
    }

    override fun getItemViewType(position: Int): Int =
        if (viewType == FileViewType.LIST) 0 else gridDensity.ordinal + 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val isGrid = viewType != 0
        val inflater = parent.context.layoutInflater
        val holder = if (isGrid) {
            val binding = FileItemGridBinding.inflate(inflater, parent, false)
            val density = GridDensity.entries[viewType - 1]
            binding.applyDensity(density)
            ViewHolder(binding)
        } else {
            ViewHolder(FileItemListBinding.inflate(inflater, parent, false))
        }
        return holder.apply {
            itemLayout.apply {
                val context = context
                val isMaterial3Theme = context.isMaterial3Theme
                if (isGrid && isMaterial3Theme) {
                    foregroundCompat =
                        context.getDrawableCompat(R.drawable.file_item_grid_foreground_material3)
                }
                background = if (isGrid && isMaterial3Theme) {
                    CheckableItemBackground.create(4f, 12f, context)
                } else {
                    CheckableItemBackground.create(0f, 0f, context)
                }
            }
            menuButton?.let { button ->
                val popup = PopupMenu(button.context, button).apply { inflate(R.menu.file_item) }
                popupMenu = popup
                button.setOnClickListener { popup.show() }
            }
        }
    }

    private fun FileItemGridBinding.applyDensity(density: GridDensity) {
        val inset = root.context.dpToDimensionPixelSize(density.insetDp)
        previewLayout.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            topMargin = inset
            width = root.context.dpToDimensionPixelSize(density.iconSizeDp)
            height = width
        }
        appIconBadgeImage.updateLayoutParams {
            width = root.context.dpToDimensionPixelSize(density.appMarkSizeDp)
            height = width
        }
        directoryMark.updateLayoutParams {
            width = root.context.dpToDimensionPixelSize(density.directoryMarkSizeDp)
            height = width
        }
        selectionBadge.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            width = root.context.dpToDimensionPixelSize(density.selectionBadgeSizeDp)
            height = width
            marginEnd = inset / 2
        }
        nameText.setPaddingRelative(inset, 0, inset, 0)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        throw UnsupportedOperationException()
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: List<Any>) {
        val file = getItem(position)
        val isDirectory = file.attributes.isDirectory
        val isEnabled = isFileSelectable(file) || isDirectory
        holder.itemLayout.isEnabled = isEnabled
        holder.menuButton?.isEnabled = isEnabled
        holder.popupMenu?.let { configureItemMenu(it.menu, file) }
        val path = file.path
        val checked = file in selectedFiles
        holder.itemLayout.isChecked = checked
        holder.selectionBadge?.apply {
            isVisible = selectedFiles.isNotEmpty() && (checked || isFileSelectable(file))
            isSelected = checked
        }
        holder.nameText.apply {
            if (isSingleLineCompat) {
                val nameEllipsize = nameEllipsize
                ellipsize = nameEllipsize
                isSelected = nameEllipsize == TextUtils.TruncateAt.MARQUEE
            }
        }
        if (payloads.isNotEmpty()) {
            return
        }
        bindViewHolderAnimation(holder)
        holder.itemLayout.apply {
            setOnClickListener {
                val file = list.getOrNull(holder.bindingAdapterPosition) ?: return@setOnClickListener
                if (selectedFiles.isEmpty()) {
                    listener.openFile(file)
                } else {
                    selectFile(file)
                }
            }
            setOnLongClickListener {
                val file = list.getOrNull(holder.bindingAdapterPosition) ?: return@setOnLongClickListener false
                if (viewType == FileViewType.GRID && isDirectory && !isFileSelectable(file)) {
                    listener.clearSelectedFiles()
                    listener.selectFile(file, true)
                } else if (selectedFiles.isEmpty() || viewType == FileViewType.GRID) {
                    selectFile(file)
                } else {
                    listener.openFile(file)
                }
                true
            }
        }
        holder.iconLayout?.setOnClickListener {
            list.getOrNull(holder.bindingAdapterPosition)?.let(::selectFile)
        }
        val iconRes = file.mimeType.iconRes
        holder.iconImage?.apply {
            isVisible = true
            setImageResource(iconRes)
        }
        holder.directoryThumbnailImage?.isVisible = isDirectory
        holder.directoryMark?.apply {
            val mark = if (isDirectory) standardDirectoryIcon(path) else null
            isVisible = mark != null
            if (mark != null) setImageResource(mark)
        }
        val supportsThumbnail = file.supportsThumbnail
        val shouldLoadThumbnailIcon = supportsThumbnail && holder.thumbnailIconImage != null &&
            file.mimeType.isApk
        val attributes = file.attributes
        holder.thumbnailIconImage?.apply {
            dispose()
            isVisible = !isDirectory
            setImageResource(iconRes)
            if (shouldLoadThumbnailIcon) {
                load(path to attributes) { placeholder(iconRes); error(iconRes) }
            }
        }
        holder.thumbnailImage.apply {
            dispose()
            setImageDrawable(null)
            val shouldLoadThumbnail = supportsThumbnail && !shouldLoadThumbnailIcon
            isVisible = shouldLoadThumbnail
            if (shouldLoadThumbnail) {
                load(path to attributes) {
                    listener { _, _ ->
                        val iconImage = holder.thumbnailIconImage ?: holder.iconImage
                        iconImage?.isVisible = false
                    }
                }
            }
        }
        holder.appIconBadgeImage?.apply {
            dispose()
            setImageDrawable(null)
            val mark = holder.appFolderLayout ?: this
            mark.visibility = View.INVISIBLE
            holder.listCheckBadge?.translationX = 0f
            file.appDirectoryPackageName?.let { packageName ->
                load(AppIconPackageName(packageName)) {
                    listener(onSuccess = { _, _ ->
                        mark.visibility = View.VISIBLE
                        holder.listCheckBadge?.let { check ->
                            val inset = check.context.dpToDimensionPixelSize(4).toFloat()
                            check.translationX = if (check.layoutDirection == View.LAYOUT_DIRECTION_RTL) -inset else inset
                        }
                    })
                }
            }
        }
        holder.badgeImage?.apply {
            val badgeIconRes = if (file.attributesNoFollowLinks.isSymbolicLink) {
                if (file.isSymbolicLinkBroken) {
                    R.drawable.error_badge_icon_18dp
                } else {
                    R.drawable.symbolic_link_badge_icon_18dp
                }
            } else if (file.attributesNoFollowLinks.isEncrypted()) {
                R.drawable.encrypted_badge_icon_18dp
            } else {
                null
            }
            val hasBadge = badgeIconRes != null
            isVisible = hasBadge
            if (hasBadge) {
                setImageResource(badgeIconRes!!)
            } else {
                setImageDrawable(null)
            }
        }
        holder.nameText.text = file.name
        holder.descriptionText?.text = if (isDirectory) {
            null
        } else {
            val context = holder.descriptionText!!.context
            val lastModificationTime = attributes.lastModifiedTime().toInstant()
                .formatShort(context)
            val size = attributes.fileSize.formatHumanReadable(context)
            val descriptionSeparator = context.getString(R.string.file_item_description_separator)
            listOf(lastModificationTime, size).joinToString(descriptionSeparator)
        }
        holder.popupMenu?.setOnMenuItemClickListener { action ->
            list.getOrNull(holder.bindingAdapterPosition)?.let { performItemAction(action.itemId, it) } ?: false
        }
    }

    internal fun configureItemMenu(menu: Menu, file: FileItem) {
        val readOnly = file.path.fileSystem.isReadOnly || pickOptions?.readOnly == true
        val inArchive = file.path.isArchivePath
        menu.findItem(R.id.action_cut).isVisible = pickOptions == null && !readOnly
        menu.findItem(R.id.action_copy).apply {
            isVisible = pickOptions == null
            setTitle(if (inArchive) R.string.file_item_action_extract else R.string.copy)
        }
        menu.findItem(R.id.action_delete).isVisible = !readOnly
        menu.findItem(R.id.action_rename).isVisible = !readOnly
        menu.findItem(R.id.action_extract).isVisible = file.isArchiveFile
        menu.findItem(R.id.action_archive).isVisible = !inArchive
        menu.findItem(R.id.action_add_bookmark).isVisible = file.attributes.isDirectory
    }

    internal fun performItemAction(id: Int, file: FileItem): Boolean {
        when (id) {
            R.id.action_open_with -> listener.openFileWith(file)
            R.id.action_cut -> listener.cutFile(file)
            R.id.action_copy -> listener.copyFile(file)
            R.id.action_delete -> listener.confirmDeleteFile(file)
            R.id.action_rename -> listener.showRenameFileDialog(file)
            R.id.action_extract -> listener.extractFile(file)
            R.id.action_archive -> listener.showCreateArchiveDialog(file)
            R.id.action_share -> listener.shareFile(file)
            R.id.action_copy_path -> listener.copyPath(file)
            R.id.action_add_bookmark -> listener.addBookmark(file)
            R.id.action_create_shortcut -> listener.createShortcut(file)
            R.id.action_properties -> listener.showPropertiesDialog(file)
            else -> return false
        }
        return true
    }

    override fun getPopupText(view: View, position: Int): CharSequence {
        // The fast scroller may still hold a position from the previous layout during a diff.
        val file = list.getOrNull(position) ?: return ""
        return when (sortOptions.by) {
            FileSortOptions.By.NAME -> file.name.take(1).uppercase(Locale.getDefault())
            FileSortOptions.By.TYPE -> file.extension.uppercase(Locale.getDefault())
            FileSortOptions.By.SIZE -> file.attributes.fileSize.formatHumanReadable(view.context)
            FileSortOptions.By.LAST_MODIFIED ->
                file.attributes.lastModifiedTime().toInstant().formatShort(view.context)
        }
    }

    override val isAnimationEnabled: Boolean
        get() = isSearching && Settings.FILE_LIST_ANIMATION.valueCompat

    companion object {
        private val PAYLOAD_STATE_CHANGED = Any()

        internal val ITEM_CALLBACK = object : DiffUtil.ItemCallback<FileItem>() {
            override fun areItemsTheSame(oldItem: FileItem, newItem: FileItem): Boolean =
                oldItem.path == newItem.path

            override fun areContentsTheSame(oldItem: FileItem, newItem: FileItem): Boolean {
                val oldAttributes = oldItem.attributes
                val newAttributes = newItem.attributes
                val oldLink = oldItem.attributesNoFollowLinks
                val newLink = newItem.attributesNoFollowLinks
                return oldItem.mimeType == newItem.mimeType && oldItem.isHidden == newItem.isHidden &&
                    oldItem.symbolicLinkTarget == newItem.symbolicLinkTarget &&
                    oldLink.isSymbolicLink == newLink.isSymbolicLink &&
                    (!oldLink.isSymbolicLink || oldItem.isSymbolicLinkBroken == newItem.isSymbolicLinkBroken) &&
                    oldLink.isEncrypted() == newLink.isEncrypted() &&
                    oldAttributes.isDirectory == newAttributes.isDirectory &&
                    oldAttributes.size() == newAttributes.size() &&
                    oldAttributes.lastModifiedTime() == newAttributes.lastModifiedTime() &&
                    // NIO exposes provider-defined keys as nullable Object values. An identity
                    // change can reveal a replacement even with the same path, size and mtime.
                    Objects.equals(oldAttributes.fileKey(), newAttributes.fileKey()) &&
                    oldItem.supportsThumbnail == newItem.supportsThumbnail
            }
        }
    }

    class ViewHolder private constructor(
        root: View,
        val itemLayout: CheckableForegroundLinearLayout,
        val iconLayout: View?,
        val iconImage: ImageView?,
        val directoryThumbnailImage: ImageView?,
        val directoryMark: ImageView?,
        val thumbnailIconImage: ImageView?,
        val thumbnailImage: ImageView,
        val appIconBadgeImage: ImageView?,
        val badgeImage: ImageView?,
        val selectionBadge: View?,
        val nameText: TextView,
        val descriptionText: TextView?,
        val menuButton: ImageButton?
    ) : RecyclerView.ViewHolder(root) {
        constructor(binding: FileItemListBinding) : this(
            binding.root,
            binding.itemLayout,
            binding.iconLayout,
            binding.iconImage,
            null,
            null,
            null,
            binding.thumbnailImage,
            binding.appIconBadgeImage,
            binding.badgeImage,
            null,
            binding.nameText,
            binding.descriptionText,
            binding.menuButton
        )

        constructor(binding: FileItemGridBinding) : this(
            binding.root, binding.itemLayout, null, null, binding.directoryThumbnailImage,
            binding.directoryMark, binding.thumbnailIconImage, binding.thumbnailImage,
            binding.appIconBadgeImage, binding.badgeImage, binding.selectionBadge, binding.nameText, null, null
        )

        val appFolderLayout: View? = iconLayout?.findViewById(R.id.appFolderLayout)
        val listCheckBadge: View? = iconLayout?.findViewById(R.id.listCheckBadge)

        var popupMenu: PopupMenu? = null
    }

    interface Listener {
        fun clearSelectedFiles()
        fun selectFile(file: FileItem, selected: Boolean)
        fun selectFiles(files: FileItemSet, selected: Boolean)
        fun openFile(file: FileItem)
        fun openFileWith(file: FileItem)
        fun cutFile(file: FileItem)
        fun copyFile(file: FileItem)
        fun confirmDeleteFile(file: FileItem)
        fun showRenameFileDialog(file: FileItem)
        fun extractFile(file: FileItem)
        fun showCreateArchiveDialog(file: FileItem)
        fun shareFile(file: FileItem)
        fun copyPath(file: FileItem)
        fun addBookmark(file: FileItem)
        fun createShortcut(file: FileItem)
        fun showPropertiesDialog(file: FileItem)
    }
}
