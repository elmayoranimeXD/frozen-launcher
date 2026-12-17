package com.example.ui.drawer

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.GridLayoutManager
import android.view.GestureDetector
import android.view.MotionEvent
import com.example.R
import com.example.data.db.AppEntryEntity
import com.example.data.prefs.LabelHideScope
import com.example.data.prefs.PerformanceProfile
import com.example.data.prefs.PrivateSpaceGesture
import com.example.databinding.FragmentAppDrawerBinding
import com.example.theme.ResolvedFrostTheme
import com.example.ui.LauncherViewModel
import com.example.ui.common.AppGridAdapter
import com.example.ui.util.BlurHelper
import com.example.ui.util.FrostTypographySp
import com.example.ui.util.GlassSurfaceTier
import com.example.ui.util.HapticHelper
import com.example.ui.util.MotionHelper
import kotlinx.coroutines.launch

class AppDrawerFragment : Fragment() {

    companion object {
        private const val ARG_FOCUS_SEARCH = "arg_focus_search"

        fun newInstance(focusSearch: Boolean): AppDrawerFragment {
            return AppDrawerFragment().apply {
                arguments = Bundle().apply {
                    putBoolean(ARG_FOCUS_SEARCH, focusSearch)
                }
            }
        }
    }

    private var _binding: FragmentAppDrawerBinding? = null
    private val binding get() = _binding!!

    private val viewModel: LauncherViewModel by activityViewModels()

    private var adapter: AppGridAdapter? = null
    private lateinit var gridLayoutManager: GridLayoutManager
    private var allApps: List<AppEntryEntity> = emptyList()
    private var currentQuery: String = ""
    private var pendingFocusOnReady: Boolean = false
    private val defaultItemAnimator = DefaultItemAnimator()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAppDrawerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val spanCount = if (resources.configuration.screenWidthDp >= 600) 6 else 4
        val vm = viewModel
        val initialTheme = vm.resolvedTheme.value
        val appGridAdapter = AppGridAdapter(iconCache = vm.iconCache).apply {
            updateTheme(initialTheme)
            setHideLabels(vm.preferences.value.shouldHideLabels(LabelHideScope.DRAWER))
            // Listeners asignables en onViewCreated que delegan en ViewModel (sin capturar Fragment/Activity)
            onAppClickListener = { entry, itemView ->
                vm.requestLaunchApp(entry, itemView)
            }
            onAppLongClickListener = { entry, itemView ->
                vm.requestAppContextMenu(entry, itemView)
            }
        }
        adapter = appGridAdapter

        gridLayoutManager = GridLayoutManager(view.context, spanCount).apply {
            initialPrefetchItemCount = spanCount * 4
        }

        binding.rvAllApps.apply {
            layoutManager = gridLayoutManager
            this.adapter = appGridAdapter
            setHasFixedSize(true)
            setItemViewCacheSize(24)
            setRecycledViewPool(vm.sharedAppGridViewPool)
        }
        applyThemeToDrawerChrome(initialTheme)

        binding.btnDrawerBack.setOnClickListener {
            if (!isAdded) return@setOnClickListener
            HapticHelper.tap(it, vm.preferences.value.hapticsEnabled)
            vm.closeOverlay()
        }
        MotionHelper.attachPressScaleFeedback(binding.btnDrawerBack) { vm.resolvedTheme.value }

        binding.btnDrawerClearSearch.setOnClickListener {
            _binding?.etDrawerSearch?.setText("")
        }

        binding.etDrawerSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                currentQuery = s?.toString()?.trim().orEmpty()
                _binding?.btnDrawerClearSearch?.visibility =
                    if (currentQuery.isEmpty()) View.GONE else View.VISIBLE
                applyFilter()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        // Gesto configurable para abrir el Espacio privado desde el cajón
        val headerDoubleTapDetector = GestureDetector(
            view.context,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (vm.preferences.value.privateSpaceGesture == PrivateSpaceGesture.DOUBLE_TAP_HEADER) {
                        HapticHelper.longPress(binding.drawerSearchCard, vm.preferences.value.hapticsEnabled)
                        vm.requestOpenPrivateSpace(fromSettings = false)
                        return true
                    }
                    return false
                }
            }
        )
        binding.tvDrawerStats.setOnTouchListener { _, event ->
            headerDoubleTapDetector.onTouchEvent(event)
            true
        }
        binding.drawerSearchCard.setOnTouchListener { _, event ->
            headerDoubleTapDetector.onTouchEvent(event)
            false
        }
        binding.drawerSearchCard.setOnLongClickListener {
            if (vm.preferences.value.privateSpaceGesture == PrivateSpaceGesture.LONG_PRESS_SEARCH) {
                HapticHelper.longPress(it, vm.preferences.value.hapticsEnabled)
                vm.requestOpenPrivateSpace(fromSettings = false)
                true
            } else {
                false
            }
        }
        binding.etDrawerSearch.setOnLongClickListener {
            if (vm.preferences.value.privateSpaceGesture == PrivateSpaceGesture.LONG_PRESS_SEARCH &&
                binding.etDrawerSearch.text.isNullOrEmpty()
            ) {
                HapticHelper.longPress(it, vm.preferences.value.hapticsEnabled)
                vm.requestOpenPrivateSpace(fromSettings = false)
                true
            } else {
                false
            }
        }

        val focusInitial = pendingFocusOnReady || (arguments?.getBoolean(ARG_FOCUS_SEARCH, false) == true)
        pendingFocusOnReady = false
        if (focusInitial) {
            focusSearchField()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    vm.visibleApps.collect { list ->
                        allApps = list.toList()
                        applyFilter()
                    }
                }

                launch {
                    vm.preferences.collect { prefs ->
                        _binding?.let { b ->
                            adapter?.setHideLabels(
                                prefs.shouldHideLabels(LabelHideScope.DRAWER),
                                b.rvAllApps
                            )
                        }
                    }
                }

                launch {
                    vm.iconCache.batchReadyPackages.collect { readyPackages ->
                        val b = _binding ?: return@collect
                        adapter?.notifyBatchReady(readyPackages, b.rvAllApps)
                    }
                }

                launch {
                    vm.resolvedTheme.collect { theme ->
                        applyThemeToDrawerChrome(theme)
                        _binding?.let { b ->
                            adapter?.updateTheme(theme, b.rvAllApps)
                        }
                    }
                }
            }
        }
    }

    private fun applyThemeToDrawerChrome(theme: ResolvedFrostTheme) {
        val b = _binding ?: return
        BlurHelper.applyGlassSurface(
            view = b.drawerSearchCard,
            theme = theme,
            cornerRadiusDp = theme.dockCornerRadiusDp,
            alpha = maxOf(theme.drawerAlpha, 205).coerceIn(0, 255),
            shadowElevationDp = 6f,
            tier = GlassSurfaceTier.BASE
        )
        b.etDrawerSearch.setTextColor(theme.textColor)
        b.etDrawerSearch.setHintTextColor(theme.textSecondaryColor)
        b.etDrawerSearch.setTextSize(TypedValue.COMPLEX_UNIT_SP, (FrostTypographySp.BODY * theme.textScale).coerceIn(12f, 22f))
        b.etDrawerSearch.typeface = theme.typeface ?: Typeface.DEFAULT

        val iconTint = ColorStateList.valueOf(theme.textColor)
        b.btnDrawerBack.imageTintList = iconTint
        b.btnDrawerClearSearch.imageTintList = iconTint

        b.tvDrawerStats.setTextColor(theme.textSecondaryColor)
        b.tvDrawerStats.setTextSize(TypedValue.COMPLEX_UNIT_SP, (FrostTypographySp.CAPTION * theme.textScale).coerceIn(10f, 18f))
        b.tvDrawerStats.typeface = theme.typeface ?: Typeface.DEFAULT

        b.tvDrawerEmpty.setTextColor(theme.textSecondaryColor)
        b.tvDrawerEmpty.setTextSize(TypedValue.COMPLEX_UNIT_SP, (FrostTypographySp.BODY * theme.textScale).coerceIn(12f, 20f))
        b.tvDrawerEmpty.typeface = theme.typeface ?: Typeface.DEFAULT

        val targetAnimator = if (theme.performanceProfile == PerformanceProfile.LIGHT) {
            null
        } else {
            defaultItemAnimator
        }
        if (b.rvAllApps.itemAnimator !== targetAnimator) {
            b.rvAllApps.itemAnimator = targetAnimator
        }
    }

    fun onDrawerShown(focusSearch: Boolean) {
        if (!isAdded || _binding == null) {
            pendingFocusOnReady = focusSearch
            return
        }
        val b = _binding ?: return
        b.rvAllApps.scrollToPosition(0)
        if (focusSearch) {
            focusSearchField()
        } else {
            hideKeyboard()
        }
    }

    fun onDrawerHidden() {
        pendingFocusOnReady = false
        val b = _binding ?: return
        hideKeyboard()
        if (!b.etDrawerSearch.text.isNullOrEmpty()) {
            b.etDrawerSearch.setText("")
        }
        b.rvAllApps.scrollToPosition(0)
    }

    override fun onDestroyView() {
        hideKeyboard()
        binding.rvAllApps.adapter = null
        adapter?.clearListeners()
        adapter = null
        viewModel.sharedAppGridViewPool.clear()
        _binding = null
        super.onDestroyView()
    }

    private fun focusSearchField() {
        val b = _binding ?: return
        b.etDrawerSearch.requestFocus()
        b.etDrawerSearch.postDelayed({
            if (!isAdded) return@postDelayed
            val curBinding = _binding ?: return@postDelayed
            val imm = curBinding.root.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(curBinding.etDrawerSearch, InputMethodManager.SHOW_IMPLICIT)
        }, 120L)
    }

    private fun hideKeyboard() {
        val b = _binding ?: return
        val ctx = context ?: return
        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(b.etDrawerSearch.windowToken, 0)
    }

    private fun applyFilter() {
        if (!isAdded) return
        val b = _binding ?: return
        val curAdapter = adapter ?: return
        val snapshot = allApps.toList()
        val query = currentQuery
        val filtered = if (query.isBlank()) {
            snapshot
        } else {
            val q = query.lowercase()
            snapshot.filter {
                it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
            }
        }
        curAdapter.submitList(filtered)
        val suspendedCount = filtered.count { it.isSuspended }
        b.tvDrawerStats.text = if (suspendedCount > 0) {
            "${filtered.size} apps • $suspendedCount suspendidas"
        } else {
            "${filtered.size} apps"
        }
        if (filtered.isEmpty()) {
            b.tvDrawerEmpty.visibility = View.VISIBLE
            b.tvDrawerEmpty.text = if (snapshot.isEmpty()) {
                getString(R.string.drawer_empty_loading)
            } else {
                getString(R.string.drawer_empty_no_matches, query)
            }
        } else {
            b.tvDrawerEmpty.visibility = View.GONE
        }
    }
}
