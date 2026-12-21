package app.still.focus.ui

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.still.focus.R
import app.still.focus.data.AppCategory
import app.still.focus.data.AppRepository
import app.still.focus.data.InstalledAppInfo
import app.still.focus.databinding.ItemFocusAppPickBinding
import app.still.focus.databinding.SheetFocusAppsBinding
import app.still.focus.util.AppIconCache
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class FocusAppsBottomSheet : BottomSheetDialogFragment() {

    private var _b: SheetFocusAppsBinding? = null
    private val b get() = _b!!

    var onSelectionConfirmed: ((Set<String>) -> Unit)? = null

    private val selected = linkedSetOf<String>()
    private var allApps: List<InstalledAppInfo> = emptyList()
    private var query = ""
    private lateinit var adapter: PickerAdapter

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _b = SheetFocusAppsBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val pre = arguments?.getStringArrayList(ARG_SELECTED) ?: emptyList()
        selected.clear()
        selected.addAll(pre)

        adapter = PickerAdapter(selected) { pkg ->
            if (pkg in selected) selected.remove(pkg) else selected.add(pkg)
            updateCountBadge()
        }
        b.recyclerPickerApps.layoutManager = LinearLayoutManager(requireContext())
        b.recyclerPickerApps.adapter = adapter

        b.editPickerSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                query = s?.toString()?.trim()?.lowercase() ?: ""
                applyFilter()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        b.btnSelectGuarded.setOnClickListener {
            selected.addAll(allApps.filter { it.rule != null }.map { it.packageName })
            adapter.notifyDataSetChanged()
            updateCountBadge()
        }

        b.btnSelectSocial.setOnClickListener {
            selected.addAll(
                allApps.filter { it.category == AppCategory.SOCIAL || it.category == AppCategory.VIDEO }
                    .map { it.packageName }
            )
            adapter.notifyDataSetChanged()
            updateCountBadge()
        }

        b.btnClearSelection.setOnClickListener {
            selected.clear()
            adapter.notifyDataSetChanged()
            updateCountBadge()
        }

        b.btnConfirmPickedApps.setOnClickListener {
            onSelectionConfirmed?.invoke(selected.toSet())
            dismiss()
        }

        updateCountBadge()
        val ctx = requireContext()
        viewLifecycleOwner.lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                AppRepository.get(ctx).getInstalledApps(includeUsage = false)
            }
            if (_b == null) return@launch
            allApps = loaded.sortedWith(
                compareByDescending<InstalledAppInfo> { it.packageName in selected }
                    .thenByDescending { it.rule != null }
                    .thenBy { it.appName.lowercase() }
            )
            applyFilter()
        }
    }

    private fun applyFilter() {
        val filtered = if (query.isEmpty()) allApps else {
            allApps.filter {
                it.appName.lowercase().contains(query) || it.packageName.lowercase().contains(query)
            }
        }
        adapter.submit(filtered)
    }

    private fun updateCountBadge() {
        b.txtPickerCount.text = "${selected.size} selected"
    }

    override fun onDestroyView() {
        _b = null
        super.onDestroyView()
    }

    private class PickerAdapter(
        private val selected: Set<String>,
        private val onToggle: (String) -> Unit
    ) : RecyclerView.Adapter<PickerAdapter.VH>() {

        private var items: List<InstalledAppInfo> = emptyList()

        fun submit(list: List<InstalledAppInfo>) {
            items = list
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            return VH(ItemFocusAppPickBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val app = items[position]
            holder.bind(app, app.packageName in selected) {
                onToggle(app.packageName)
                notifyItemChanged(holder.bindingAdapterPosition)
            }
        }

        class VH(private val b: ItemFocusAppPickBinding) : RecyclerView.ViewHolder(b.root) {
            fun bind(app: InstalledAppInfo, isSelected: Boolean, onClick: () -> Unit) {
                b.txtPickName.text = app.appName
                b.txtPickCat.text = if (app.rule != null) "${app.category.label} · Guarded" else app.category.label
                b.imgPickIcon.setImageDrawable(AppIconCache.getIcon(b.root.context, app.packageName))
                if (isSelected) {
                    b.checkCircle.setBackgroundResource(R.drawable.bg_chip_active)
                    b.imgPickCheck.visibility = View.VISIBLE
                } else {
                    b.checkCircle.setBackgroundResource(R.drawable.bg_muted_box)
                    b.imgPickCheck.visibility = View.INVISIBLE
                }
                b.root.setOnClickListener { onClick() }
            }
        }
    }

    companion object {
        private const val ARG_SELECTED = "selected"
        fun newInstance(preselected: Set<String>): FocusAppsBottomSheet {
            return FocusAppsBottomSheet().apply {
                arguments = Bundle().apply {
                    putStringArrayList(ARG_SELECTED, ArrayList(preselected))
                }
            }
        }
    }
}
