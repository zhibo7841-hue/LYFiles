package me.zhanghai.android.files.filejob

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.core.os.bundleOf
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.MediatorLiveData
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.TransferDetailsBinding
import java.text.NumberFormat

internal fun TransferDetails.percent(): String =
    progress?.let { NumberFormat.getPercentInstance().format(it / 1000.0) } ?: "--"

/** File pages show only transfers without an open details window. Accessed on the main thread. */
internal object BackgroundTransfers {
    private val windows = mutableMapOf<Int, Int>()
    val current get() = ActiveTransfers.current.filterKeys { it !in windows }
    val rows = MediatorLiveData<Map<Int, TransferDetails>>().apply {
        addSource(ActiveTransfers.rows) { value = current }
    }

    fun windowChanged(id: Int, opened: Boolean) {
        val count = (windows[id] ?: 0) + if (opened) 1 else -1
        if (count > 0) windows[id] = count else windows.remove(id)
        rows.value = current
    }
}

class TransferDetailsDialog : AppCompatDialogFragment() {
    override fun onStart() {
        super.onStart()
        BackgroundTransfers.windowChanged(requireArguments().getInt(JOB_ID), true)
    }

    override fun onStop() {
        BackgroundTransfers.windowChanged(requireArguments().getInt(JOB_ID), false)
        super.onStop()
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val id = requireArguments().getInt(JOB_ID)
        val builder = MaterialAlertDialogBuilder(requireContext(), theme)
        val fields = TransferDetailsBinding.inflate(android.view.LayoutInflater.from(builder.context))
        val dialog = builder.setTitle(ActiveTransfers.current[id]?.title).setView(fields.root)
            .setNegativeButton(android.R.string.cancel) { _, _ -> FileJobService.cancelJob(id) }
            .setPositiveButton(R.string.hide, null)
            .create()
        ActiveTransfers.rows.observe(this) {
            val data = ActiveTransfers.current[id]
            if (data == null) {
                dismissAllowingStateLoss()
            } else {
                dialog.setTitle(data.title)
                fields.file.text = data.file
                fields.source.text = getString(R.string.transfer_from, data.source)
                fields.target.text = getString(R.string.transfer_to, data.target)
                fields.amount.text = data.amount
                fields.percent.text = data.percent()
                fields.progress.isIndeterminate = data.progress == null
                fields.progress.progress = data.progress ?: 0
                fields.speed.text = data.speed
                fields.remaining.text = getString(R.string.transfer_eta, data.remaining)
            }
        }
        return dialog
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        (activity as? TransferDetailsActivity)?.let { if (!it.isChangingConfigurations) it.finish() }
    }

    companion object {
        const val JOB_ID = "transferJobId"
        private const val TAG = "transferDetails"

        fun open(manager: FragmentManager, id: Int) {
            if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null ||
                id !in ActiveTransfers.current) return
            TransferDetailsDialog().apply { arguments = bundleOf(JOB_ID to id) }.showNow(manager, TAG)
        }
    }
}

/** Notification opens only the requested job, including when no file page is running. */
class TransferDetailsActivity : AppActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getIntExtra(TransferDetailsDialog.JOB_ID, 0)
        if (id !in ActiveTransfers.current) finish()
        else if (savedInstanceState == null) TransferDetailsDialog.open(supportFragmentManager, id)
    }
}

class TransferPickerDialog : AppCompatDialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val builder = MaterialAlertDialogBuilder(requireContext(), theme)
        val labels = android.widget.ArrayAdapter<String>(builder.context, android.R.layout.simple_list_item_1)
        var jobs = emptyList<Int>()
        val dialog = builder.setAdapter(labels) { _, index ->
            jobs.getOrNull(index)?.let { TransferDetailsDialog.open(parentFragmentManager, it) }
        }.setNegativeButton(android.R.string.cancel, null)
            .setTitle(getString(R.string.transfer_tasks, ActiveTransfers.current.size)).create()
        BackgroundTransfers.rows.observe(this) { current ->
            if (current.isEmpty()) {
                dismissAllowingStateLoss()
            } else {
                jobs = current.keys.toList()
                val names = current.values.map { it.title + " · " + it.file + "\n" + it.target }
                if ((0 until labels.count).map(labels::getItem) != names) {
                    labels.clear()
                    labels.addAll(names)
                }
                dialog.setTitle(getString(R.string.transfer_tasks, current.size))
            }
        }
        return dialog
    }
}
