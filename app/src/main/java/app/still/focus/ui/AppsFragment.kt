package app.still.focus.ui

import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import app.still.focus.R
import app.still.focus.data.AppCategory
import app.still.focus.data.AppRepository
import app.still.focus.data.InstalledAppInfo
import app.still.focus.databinding.FragmentAppsBinding
import app.still.focus.ui.adapters.AllAppsAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppsFragment : Fragment() {

    private var _b: FragmentAppsBinding? = null
    private val b get() = _b!!

    private lateinit var adapter: AllAppsAdapter
    private var allApps: List<InstalledAppInfo> = emptyList()
    private var selectedCategory: AppCategory = AppCategory.ALL
    private var queryText: String = ""
    private val chipViews = mutableListOf<Pair<AppCategory, TextView>>()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _b = FragmentAppsBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        adapter = AllAppsAdapter { app ->
            val sheet = RuleBottomSheet.newInstance(app.packageName, app.appName, app.category)
            sheet.onRuleChanged = { loadApps() }
            sheet.show(parentFragmentManager, "rule_editor")
        }

        b.recyclerApps.layoutManager = LinearLayoutManager(requireContext())
        b.recyclerApps.adapter = adapter

        buildChips()

        b.editSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                queryText = s?.toString()?.trim()?.lowercase() ?: ""
                applyFilter()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        loadApps()
    }

    private fun buildChips() {
        val ctx = requireContext()
        val dp = resources.displayMetrics.density
        b.chipsContainer.removeAllViews()
        chipViews.clear()

        AppCategory.values().forEachIndexed { idx, cat ->
            val tv = TextView(ctx).apply {
                text = cat.label
                textSize = 12.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding((15 * dp).toInt(), (8 * dp).toInt(), (15 * dp).toInt(), (8 * dp).toInt())
                setOnClickListener {
                    selectedCategory = cat
                    updateChipStyles()
                    applyFilter()
                }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                if (idx > 0) marginStart = (8 * dp).toInt()
            }
            b.chipsContainer.addView(tv, lp)
            chipViews.add(cat to tv)
        }
        updateChipStyles()
    }

    private fun updateChipStyles() {
        val ctx = context ?: return
        chipViews.forEach { (cat, tv) ->
            if (cat == selectedCategory) {
                tv.setBackgroundResource(R.drawable.bg_chip_active)
                tv.setTextColor(ContextCompat.getColor(ctx, R.color.ink_on_accent))
            } else {
                tv.setBackgroundResource(R.drawable.bg_chip_idle)
                tv.setTextColor(ContextCompat.getColor(ctx, R.color.ink_secondary))
            }
        }
    }

    private fun loadApps() {
        val ctx = context ?: return
        b.progressApps.visibility = if (allApps.isEmpty()) View.VISIBLE else View.GONE

        viewLifecycleOwner.lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                AppRepository.get(ctx).getInstalledApps(includeUsage = true)
            }
            if (_b == null) return@launch
            allApps = loaded
            b.progressApps.visibility = View.GONE
            applyFilter()
        }
    }

    private fun applyFilter() {
        val filtered = allApps.filter { app ->
            val matchCat = when (selectedCategory) {
                AppCategory.ALL -> true
                AppCategory.GUARDED -> app.rule != null
                else -> app.category == selectedCategory
            }
            val matchQuery = queryText.isEmpty() ||
                app.appName.lowercase().contains(queryText) ||
                app.packageName.lowercase().contains(queryText)
            matchCat && matchQuery
        }
        adapter.submitList(filtered)
        b.txtAppsEmpty.visibility = if (filtered.isEmpty() && b.progressApps.visibility != View.VISIBLE) {
            View.VISIBLE
        } else {
            View.GONE
        }
    }

    override fun onDestroyView() {
        _b = null
        super.onDestroyView()
    }
}
