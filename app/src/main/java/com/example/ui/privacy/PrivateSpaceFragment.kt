package com.example.ui.privacy

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import com.example.FrostLauncherApp
import com.example.R
import com.example.databinding.FragmentPrivateSpaceBinding
import com.example.theme.ResolvedFrostTheme
import com.example.ui.LauncherViewModel
import com.example.ui.common.AppGridAdapter
import com.example.ui.util.BlurHelper
import com.example.ui.util.FrostTypographySp
import com.example.ui.util.GlassSurfaceTier
import com.example.ui.util.HapticHelper
import com.example.ui.util.MotionHelper
import com.example.ui.util.showFrostThemed
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

/**
 * Espacio privado (v4c): lista las apps ocultas tras autenticación biométrica/credencial.
 * Permite abrirlas, congelarlas/descongelarlas (menú contextual completo), añadir nuevas apps
 * ocultas o sacarlas del Espacio privado.
 */
class PrivateSpaceFragment : Fragment() {

    private var _binding: FragmentPrivateSpaceBinding? = null
    private val binding get() = _binding!!

    private val viewModel: LauncherViewModel by activityViewModels()
    private var adapter: AppGridAdapter? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentPrivateSpaceBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val vm = viewModel
        val spanCount = if (resources.configuration.screenWidthDp >= 600) 6 else 4
        val initialTheme = vm.resolvedTheme.value
        val appGridAdapter = AppGridAdapter(iconCache = vm.iconCache).apply {
            updateTheme(initialTheme)
            onAppClickListener = { entry, itemView ->
                vm.requestLaunchApp(entry, itemView)
            }
            onAppLongClickListener = { entry, itemView ->
                vm.requestAppContextMenu(entry, itemView)
            }
        }
        adapter = appGridAdapter

        binding.rvPrivateSpaceApps.apply {
            layoutManager = GridLayoutManager(view.context, spanCount)
            this.adapter = appGridAdapter
            setHasFixedSize(false)
            setItemViewCacheSize(16)
        }

        binding.btnPrivateSpaceBack.setOnClickListener {
            HapticHelper.tap(it, vm.preferences.value.hapticsEnabled)
            vm.closeOverlay()
        }
        binding.btnPrivateSpaceLockNow.setOnClickListener {
            HapticHelper.tap(it, vm.preferences.value.hapticsEnabled)
            (requireActivity().application as FrostLauncherApp).privacyManager.lockPrivateSpace()
            vm.closeOverlay()
        }
        binding.btnPrivateSpaceAdd.setOnClickListener {
            HapticHelper.tap(it, vm.preferences.value.hapticsEnabled)
            showPickAppsToHideDialog()
        }
        MotionHelper.attachPressScaleFeedback(binding.btnPrivateSpaceBack) { vm.resolvedTheme.value }
        MotionHelper.attachPressScaleFeedback(binding.btnPrivateSpaceLockNow) { vm.resolvedTheme.value }
        MotionHelper.attachPressScaleFeedback(binding.btnPrivateSpaceAdd) { vm.resolvedTheme.value }

        applyTheme(initialTheme)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    vm.hiddenApps.collect { list ->
                        adapter?.submitList(list)
                        _binding?.tvPrivateSpaceEmpty?.visibility =
                            if (list.isEmpty()) View.VISIBLE else View.GONE
                    }
                }
                launch {
                    vm.iconCache.batchReadyPackages.collect { ready ->
                        val b = _binding ?: return@collect
                        adapter?.notifyBatchReady(ready, b.rvPrivateSpaceApps)
                    }
                }
                launch {
                    vm.resolvedTheme.collect { theme ->
                        applyTheme(theme)
                        _binding?.let { b ->
                            adapter?.updateTheme(theme, b.rvPrivateSpaceApps)
                        }
                    }
                }
            }
        }
    }

    private fun showPickAppsToHideDialog() {
        val ctx = context ?: return
        val selfPkg = ctx.packageName
        val candidates = viewModel.visibleApps.value
            .filter { it.packageName != selfPkg }
            .sortedBy { it.label.lowercase() }
        if (candidates.isEmpty()) return

        val labels = candidates.map { it.label }.toTypedArray()
        val checked = BooleanArray(candidates.size) { false }

        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.privacy_private_space_add_btn)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                if (which in checked.indices) checked[which] = isChecked
            }
            .setPositiveButton(R.string.save) { _, _ ->
                val toHide = candidates
                    .filterIndexed { idx, _ -> checked.getOrNull(idx) == true }
                    .map { it.packageName }
                    .toSet()
                if (toHide.isNotEmpty()) {
                    viewModel.hideApps(toHide)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(viewModel.resolvedTheme.value)
    }

    private fun applyTheme(theme: ResolvedFrostTheme) {
        val b = _binding ?: return
        BlurHelper.applyGlassSurface(
            view = b.privateSpaceHeaderCard,
            theme = theme,
            cornerRadiusDp = theme.dockCornerRadiusDp,
            alpha = maxOf(theme.settingsAlpha, 210).coerceIn(0, 255),
            shadowElevationDp = 6f,
            tier = GlassSurfaceTier.ELEVATED
        )
        val iconTint = ColorStateList.valueOf(theme.textColor)
        b.btnPrivateSpaceBack.imageTintList = iconTint
        b.ivPrivateSpaceLock.imageTintList = ColorStateList.valueOf(theme.accentColor)
        b.tvPrivateSpaceTitle.setTextColor(theme.textColor)
        b.tvPrivateSpaceTitle.typeface = theme.typeface ?: Typeface.DEFAULT_BOLD
        b.tvPrivateSpaceTitle.setTextSize(
            TypedValue.COMPLEX_UNIT_SP,
            (FrostTypographySp.WIDGET_TITLE * 1.15f * theme.textScale).coerceIn(14f, 22f)
        )
        b.btnPrivateSpaceAdd.setTextColor(theme.accentColor)
        b.btnPrivateSpaceLockNow.setTextColor(theme.textColor)
        b.tvPrivateSpaceSubtitle.setTextColor(theme.textSecondaryColor)
        b.tvPrivateSpaceSubtitle.typeface = theme.typeface ?: Typeface.DEFAULT
        b.tvPrivateSpaceNotice.setTextColor(theme.accentColor)
        b.tvPrivateSpaceNotice.typeface = theme.typeface ?: Typeface.DEFAULT_BOLD
        b.tvPrivateSpaceEmpty.setTextColor(theme.textSecondaryColor)
        b.tvPrivateSpaceEmpty.typeface = theme.typeface ?: Typeface.DEFAULT
    }

    override fun onDestroyView() {
        binding.rvPrivateSpaceApps.adapter = null
        adapter?.clearListeners()
        adapter = null
        _binding = null
        super.onDestroyView()
    }
}
