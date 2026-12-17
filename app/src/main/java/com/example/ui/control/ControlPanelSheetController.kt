package com.example.ui.control

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.graphics.ColorUtils
import com.example.R
import com.example.control.ControlPanelManager
import com.example.control.ControlPanelState
import com.example.control.ControlToggleType
import com.example.databinding.OverlayControlPanelBinding
import com.example.theme.ResolvedFrostTheme
import com.example.ui.util.BlurHelper
import com.example.ui.util.HapticHelper
import kotlin.math.roundToInt

/**
 * Controlador de la hoja flotante de cristal (v5a) dentro de MainActivity.
 * Adquiere los observadores de ControlPanelManager solo mientras está visible
 * y los libera al cerrarse.
 */
class ControlPanelSheetController(
    private val context: Context,
    private val binding: OverlayControlPanelBinding,
    private val manager: ControlPanelManager,
    private val hapticsEnabledProvider: () -> Boolean,
    private val quickPrivacyProvider: () -> Boolean,
    private val onStartSystemIntent: (Intent) -> Unit,
    private val onFeedbackMessage: (String) -> Unit,
    private val onVisibilityChanged: (Boolean) -> Unit
) {
    private var currentTheme: ResolvedFrostTheme = ResolvedFrostTheme()
    private var lastState: ControlPanelState = manager.state.value

    val isVisible: Boolean
        get() = binding.controlPanelOverlayRoot.visibility == View.VISIBLE

    init {
        binding.controlPanelScrim.setOnClickListener { close() }
        binding.btnControlSheetClose.setOnClickListener {
            HapticHelper.tap(it, hapticsEnabledProvider())
            close()
        }
        binding.controlPanelSheetContent.listener = object : ControlPanelContentView.Listener {
            override fun onToggleClicked(toggle: ControlToggleType, anchorView: View) {
                HapticHelper.tap(anchorView, hapticsEnabledProvider())
                manager.toggleControl(
                    toggle = toggle,
                    onOpenSystemIntent = { intent ->
                        close()
                        onStartSystemIntent(intent)
                    },
                    onFeedbackMessage = onFeedbackMessage
                )
            }

            override fun onBrightnessChanged(value: Int, fromFinalRelease: Boolean) {
                manager.setBrightness(
                    value = value,
                    commitPrivileged = fromFinalRelease,
                    onNeedWriteSettingsPermission = {
                        ControlPanelContentView.showWriteSettingsRationaleDialog(context, currentTheme)
                    }
                )
            }

            override fun onVolumeChanged(value: Int) {
                manager.setMediaVolume(value)
            }

            override fun onEnableMediaAccessClicked() {
                HapticHelper.tap(binding.controlPanelSheetCard, hapticsEnabledProvider())
                ControlPanelContentView.showMediaAccessGuidanceDialog(context, currentTheme)
            }

            override fun onMediaPreviousClicked() {
                HapticHelper.tap(binding.controlPanelSheetCard, hapticsEnabledProvider())
                manager.mediaPrevious()
            }

            override fun onMediaPlayPauseClicked() {
                HapticHelper.tap(binding.controlPanelSheetCard, hapticsEnabledProvider())
                manager.mediaPlayPause()
            }

            override fun onMediaNextClicked() {
                HapticHelper.tap(binding.controlPanelSheetCard, hapticsEnabledProvider())
                manager.mediaNext()
            }
        }
        binding.controlPanelSheetContent.configureDisplay(
            showMediaCard = true,
            compactMode = false,
            quickPrivacyMode = quickPrivacyProvider()
        )
        applyTheme(currentTheme)
    }

    fun open() {
        if (isVisible) return
        manager.acquireObserver(OBSERVER_TOKEN)
        binding.controlPanelSheetContent.configureDisplay(
            showMediaCard = true,
            compactMode = false,
            quickPrivacyMode = quickPrivacyProvider()
        )
        renderState(manager.state.value)
        binding.controlPanelOverlayRoot.visibility = View.VISIBLE
        val animMs = if (currentTheme.performanceProfile == com.example.data.prefs.PerformanceProfile.LIGHT) 0L else 180L
        if (animMs > 0L) {
            binding.controlPanelScrim.alpha = 0f
            binding.controlPanelScrim.animate()
                .alpha(1f)
                .setDuration(animMs)
                .start()
            binding.controlPanelSheetCard.alpha = 0f
            binding.controlPanelSheetCard.translationY = -dp(24).toFloat()
            binding.controlPanelSheetCard.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(animMs)
                .setInterpolator(DecelerateInterpolator())
                .start()
        } else {
            binding.controlPanelScrim.alpha = 1f
            binding.controlPanelSheetCard.alpha = 1f
            binding.controlPanelSheetCard.translationY = 0f
        }
        onVisibilityChanged(true)
    }

    fun close() {
        if (!isVisible) return
        binding.controlPanelScrim.animate().cancel()
        binding.controlPanelSheetCard.animate().cancel()
        binding.controlPanelOverlayRoot.visibility = View.GONE
        manager.releaseObserver(OBSERVER_TOKEN)
        onVisibilityChanged(false)
    }

    fun updateTheme(theme: ResolvedFrostTheme) {
        currentTheme = theme
        applyTheme(theme)
        renderState(lastState)
    }

    fun updateQuickPrivacy(active: Boolean) {
        binding.controlPanelSheetContent.configureDisplay(
            showMediaCard = true,
            compactMode = false,
            quickPrivacyMode = active
        )
    }

    fun renderState(state: ControlPanelState) {
        lastState = state
        binding.controlPanelSheetContent.renderState(state, currentTheme)
        binding.tvControlSheetModeChip.text = if (state.hasPrivilegedExecutor && state.activeExecutorName.isNotBlank()) {
            context.getString(R.string.control_mode_direct, state.activeExecutorName)
        } else {
            context.getString(R.string.control_mode_system)
        }
    }

    fun release() {
        binding.controlPanelScrim.animate().cancel()
        binding.controlPanelSheetCard.animate().cancel()
        manager.releaseObserver(OBSERVER_TOKEN)
    }

    private fun applyTheme(theme: ResolvedFrostTheme) {
        BlurHelper.applyBlueLiquidGlassSurface(
            view = binding.controlPanelSheetCard,
            theme = theme,
            cornerRadiusDp = maxOf(theme.appBarCornerRadiusDp, 22f)
        )
        val boldFace = theme.typeface ?: Typeface.DEFAULT_BOLD
        binding.tvControlSheetTitle.setTextColor(theme.textColor)
        binding.tvControlSheetTitle.typeface = boldFace
        binding.btnControlSheetClose.imageTintList = ColorStateList.valueOf(theme.textColor)
        binding.tvControlSheetModeChip.apply {
            setTextColor(theme.accentColor)
            typeface = boldFace
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(99).toFloat()
                setColor(ColorUtils.setAlphaComponent(theme.accentColor, if (theme.isDark) 44 else 30))
                setStroke(dp(1), ColorUtils.setAlphaComponent(theme.accentColor, 95))
            }
        }
        binding.controlPanelSheetPillHandle.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(99).toFloat()
            setColor(ColorUtils.setAlphaComponent(theme.textColor, 90))
        }
        binding.controlPanelSheetContent.applyTheme(theme)
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).roundToInt()

    companion object {
        const val OBSERVER_TOKEN = "control_panel_sheet"
    }
}
