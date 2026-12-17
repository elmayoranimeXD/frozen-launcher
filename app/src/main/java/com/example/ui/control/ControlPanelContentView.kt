package com.example.ui.control

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
import android.util.AttributeSet
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.example.R
import com.example.control.ControlPanelState
import com.example.control.ControlToggleType
import com.example.databinding.ViewControlPanelContentBinding
import com.example.theme.ResolvedFrostTheme
import com.example.ui.util.FrostTypographySp
import com.example.ui.util.concentricInnerRadiusDp
import com.example.ui.util.showFrostThemed
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.math.roundToInt

/**
 * Vista compartida del Panel de control (v5a) reutilizada tanto en el widget del escritorio
 * como en la hoja flotante de cristal.
 *
 * Estilo Blue Liquid Glass sin RenderEffect por elemento ni animaciones permanentes.
 */
@SuppressLint("ClickableViewAccessibility")
class ControlPanelContentView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    interface Listener {
        fun onToggleClicked(toggle: ControlToggleType, anchorView: View)
        fun onBrightnessChanged(value: Int, fromFinalRelease: Boolean)
        fun onVolumeChanged(value: Int)
        fun onEnableMediaAccessClicked()
        fun onMediaPreviousClicked()
        fun onMediaPlayPauseClicked()
        fun onMediaNextClicked()
    }

    private val binding = ViewControlPanelContentBinding.inflate(LayoutInflater.from(context), this, true)

    var listener: Listener? = null

    private var currentTheme: ResolvedFrostTheme = ResolvedFrostTheme()
    private var currentState: ControlPanelState = ControlPanelState()
    private var showMediaCard: Boolean = true
    private var compactMode: Boolean = false
    private var quickPrivacyMode: Boolean = false
    private var isDraggingBrightness: Boolean = false
    private var isDraggingVolume: Boolean = false
    private var isUpdatingSeekBars: Boolean = false

    init {
        orientation = VERTICAL
        setupInteractions()
        applyRoundedArtOutline()
    }

    private fun applyRoundedArtOutline() {
        val radiusPx = dp(10).toFloat()
        binding.ivControlMediaArt.clipToOutline = true
        binding.ivControlMediaArt.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
            }
        }
    }

    private fun setupInteractions() {
        binding.tileControlWifi.setOnClickListener {
            listener?.onToggleClicked(ControlToggleType.WIFI, it)
        }
        binding.tileControlBluetooth.setOnClickListener {
            listener?.onToggleClicked(ControlToggleType.BLUETOOTH, it)
        }
        binding.tileControlMobileData.setOnClickListener {
            listener?.onToggleClicked(ControlToggleType.MOBILE_DATA, it)
        }
        binding.tileControlFlashlight.setOnClickListener {
            listener?.onToggleClicked(ControlToggleType.FLASHLIGHT, it)
        }

        // Evitar que DesktopPagerView robe el arrastre horizontal de los SeekBars
        val preventParentIntercept = OnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            false
        }
        binding.seekControlBrightness.setOnTouchListener(preventParentIntercept)
        binding.seekControlVolume.setOnTouchListener(preventParentIntercept)

        binding.seekControlBrightness.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || isUpdatingSeekBars) return
                updateBrightnessLabel(progress)
                listener?.onBrightnessChanged(progress, fromFinalRelease = false)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isDraggingBrightness = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isDraggingBrightness = false
                val progress = seekBar?.progress ?: return
                updateBrightnessLabel(progress)
                listener?.onBrightnessChanged(progress, fromFinalRelease = true)
            }
        })

        binding.seekControlVolume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || isUpdatingSeekBars) return
                updateVolumeLabel(progress, seekBar?.max ?: 15)
                listener?.onVolumeChanged(progress)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isDraggingVolume = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isDraggingVolume = false
            }
        })

        binding.btnControlMediaEnable.setOnClickListener {
            listener?.onEnableMediaAccessClicked()
        }
        binding.btnControlMediaPrev.setOnClickListener {
            listener?.onMediaPreviousClicked()
        }
        binding.btnControlMediaPlayPause.setOnClickListener {
            listener?.onMediaPlayPauseClicked()
        }
        binding.btnControlMediaNext.setOnClickListener {
            listener?.onMediaNextClicked()
        }
    }

    fun configureDisplay(
        showMediaCard: Boolean,
        compactMode: Boolean,
        quickPrivacyMode: Boolean
    ) {
        this.showMediaCard = showMediaCard
        this.compactMode = compactMode
        this.quickPrivacyMode = quickPrivacyMode

        val tileVPad = dp(if (compactMode) 4 else 8)
        listOf(
            binding.tileControlWifi,
            binding.tileControlBluetooth,
            binding.tileControlMobileData,
            binding.tileControlFlashlight
        ).forEach { tile ->
            tile.setPadding(dp(4), tileVPad, dp(4), tileVPad)
        }

        val rowTopMargin = dp(if (compactMode) 5 else 8)
        (binding.rowControlBrightness.layoutParams as? MarginLayoutParams)?.topMargin = rowTopMargin
        (binding.rowControlVolume.layoutParams as? MarginLayoutParams)?.topMargin = dp(if (compactMode) 4 else 6)
        (binding.cardControlMedia.layoutParams as? MarginLayoutParams)?.topMargin = rowTopMargin

        binding.cardControlMedia.visibility = if (showMediaCard) View.VISIBLE else View.GONE
        renderState(currentState, currentTheme)
    }

    fun applyTheme(theme: ResolvedFrostTheme) {
        currentTheme = theme
        renderState(currentState, theme)
    }

    fun renderState(state: ControlPanelState, theme: ResolvedFrostTheme = currentTheme) {
        currentState = state
        currentTheme = theme

        val baseFace = theme.typeface ?: Typeface.DEFAULT
        val boldFace = theme.typeface ?: Typeface.DEFAULT_BOLD
        val textScale = theme.textScale.coerceIn(0.8f, 1.30f)
        val innerRadiusPx = dp(
            concentricInnerRadiusDp(theme.appBarCornerRadiusDp, 8f)
                .coerceIn(10f, 18f)
                .roundToInt()
        ).toFloat()

        styleToggleTile(
            container = binding.tileControlWifi,
            icon = binding.ivControlWifi,
            label = binding.tvControlWifi,
            active = state.wifiEnabled,
            enabled = true,
            theme = theme,
            boldFace = boldFace,
            textScale = textScale,
            cornerRadiusPx = innerRadiusPx
        )
        styleToggleTile(
            container = binding.tileControlBluetooth,
            icon = binding.ivControlBluetooth,
            label = binding.tvControlBluetooth,
            active = state.bluetoothEnabled,
            enabled = true,
            theme = theme,
            boldFace = boldFace,
            textScale = textScale,
            cornerRadiusPx = innerRadiusPx
        )
        styleToggleTile(
            container = binding.tileControlMobileData,
            icon = binding.ivControlMobileData,
            label = binding.tvControlMobileData,
            active = state.mobileDataEnabled,
            enabled = true,
            theme = theme,
            boldFace = boldFace,
            textScale = textScale,
            cornerRadiusPx = innerRadiusPx
        )
        styleToggleTile(
            container = binding.tileControlFlashlight,
            icon = binding.ivControlFlashlight,
            label = binding.tvControlFlashlight,
            active = state.flashlightEnabled,
            enabled = state.flashlightAvailable,
            theme = theme,
            boldFace = boldFace,
            textScale = textScale,
            cornerRadiusPx = innerRadiusPx
        )

        // Contenedores de cristal de los deslizadores
        binding.rowControlBrightness.background = makeGlassInnerCard(theme, innerRadiusPx, active = false)
        binding.rowControlVolume.background = makeGlassInnerCard(theme, innerRadiusPx, active = false)

        val accentTint = ColorStateList.valueOf(theme.accentColor)
        val trackBgTint = ColorStateList.valueOf(
            ColorUtils.setAlphaComponent(theme.textColor, if (theme.isDark) 58 else 42)
        )
        val iconTint = ColorStateList.valueOf(theme.textColor)

        binding.ivControlBrightness.imageTintList = iconTint
        binding.ivControlVolume.imageTintList = iconTint

        listOf(binding.seekControlBrightness, binding.seekControlVolume).forEach { seek ->
            seek.progressTintList = accentTint
            seek.thumbTintList = accentTint
            seek.progressBackgroundTintList = trackBgTint
        }

        binding.tvControlBrightnessPct.apply {
            setTextColor(theme.textSecondaryColor)
            typeface = boldFace
            setTextSize(TypedValue.COMPLEX_UNIT_SP, (10.5f * textScale).coerceIn(9.5f, 13f))
        }
        binding.tvControlVolumePct.apply {
            setTextColor(theme.textSecondaryColor)
            typeface = boldFace
            setTextSize(TypedValue.COMPLEX_UNIT_SP, (10.5f * textScale).coerceIn(9.5f, 13f))
        }

        isUpdatingSeekBars = true
        if (!isDraggingBrightness) {
            binding.seekControlBrightness.max = 255
            binding.seekControlBrightness.progress = state.brightnessValue.coerceIn(0, 255)
            updateBrightnessLabel(state.brightnessValue)
        }
        if (!isDraggingVolume) {
            val safeMax = state.volumeMax.coerceAtLeast(1)
            binding.seekControlVolume.max = safeMax
            binding.seekControlVolume.progress = state.volumeValue.coerceIn(0, safeMax)
            updateVolumeLabel(state.volumeValue, safeMax)
        }
        isUpdatingSeekBars = false

        // Tarjeta de música opcional
        binding.cardControlMedia.visibility = if (showMediaCard) View.VISIBLE else View.GONE
        if (showMediaCard) {
            binding.cardControlMedia.background = makeGlassInnerCard(theme, innerRadiusPx, active = false)
            renderMediaCard(state, theme, baseFace, boldFace, textScale)
        }
    }

    private fun renderMediaCard(
        state: ControlPanelState,
        theme: ResolvedFrostTheme,
        baseFace: Typeface,
        boldFace: Typeface,
        textScale: Float
    ) {
        val media = state.media
        if (!media.hasListenerAccess) {
            binding.layoutControlMediaRequest.visibility = View.VISIBLE
            binding.layoutControlMediaActive.visibility = View.GONE
            binding.ivControlMediaRequestIcon.imageTintList = ColorStateList.valueOf(theme.accentColor)
            binding.tvControlMediaRequestHint.apply {
                setTextColor(theme.textSecondaryColor)
                typeface = baseFace
                setTextSize(TypedValue.COMPLEX_UNIT_SP, (11f * textScale).coerceIn(9.5f, 13.5f))
            }
            binding.btnControlMediaEnable.apply {
                setTextColor(theme.onAccentColor)
                typeface = boldFace
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(99).toFloat()
                    setColor(theme.accentColor)
                }
            }
            return
        }

        binding.layoutControlMediaRequest.visibility = View.GONE
        binding.layoutControlMediaActive.visibility = View.VISIBLE

        val artBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(10).toFloat()
            setColor(ColorUtils.setAlphaComponent(theme.accentColor, if (theme.isDark) 50 else 36))
        }
        binding.ivControlMediaArt.background = artBg

        if (quickPrivacyMode) {
            binding.ivControlMediaArt.setImageResource(R.drawable.ic_music_note)
            binding.ivControlMediaArt.imageTintList = ColorStateList.valueOf(theme.accentColor)
            binding.ivControlMediaArt.setPadding(dp(8), dp(8), dp(8), dp(8))
            binding.tvControlMediaTitle.text = context.getString(R.string.control_media_privacy_masked)
            binding.tvControlMediaArtist.visibility = View.GONE
        } else if (media.hasActiveSession) {
            if (media.albumArt != null && !media.albumArt.isRecycled) {
                binding.ivControlMediaArt.imageTintList = null
                binding.ivControlMediaArt.setPadding(0, 0, 0, 0)
                binding.ivControlMediaArt.setImageBitmap(media.albumArt)
            } else {
                binding.ivControlMediaArt.setImageResource(R.drawable.ic_music_note)
                binding.ivControlMediaArt.imageTintList = ColorStateList.valueOf(theme.accentColor)
                binding.ivControlMediaArt.setPadding(dp(8), dp(8), dp(8), dp(8))
            }
            binding.tvControlMediaTitle.text = media.title.ifBlank {
                context.getString(R.string.control_media_idle)
            }
            if (media.artist.isNotBlank()) {
                binding.tvControlMediaArtist.text = media.artist
                binding.tvControlMediaArtist.visibility = View.VISIBLE
            } else {
                binding.tvControlMediaArtist.visibility = View.GONE
            }
        } else {
            binding.ivControlMediaArt.setImageResource(R.drawable.ic_music_note)
            binding.ivControlMediaArt.imageTintList = ColorStateList.valueOf(theme.textSecondaryColor)
            binding.ivControlMediaArt.setPadding(dp(8), dp(8), dp(8), dp(8))
            binding.tvControlMediaTitle.text = context.getString(R.string.control_media_idle)
            binding.tvControlMediaArtist.visibility = View.GONE
        }

        binding.tvControlMediaTitle.apply {
            setTextColor(theme.textColor)
            typeface = boldFace
            setTextSize(TypedValue.COMPLEX_UNIT_SP, (FrostTypographySp.BODY * 0.90f * textScale).coerceIn(10.5f, 15f))
        }
        binding.tvControlMediaArtist.apply {
            setTextColor(theme.textSecondaryColor)
            typeface = baseFace
            setTextSize(TypedValue.COMPLEX_UNIT_SP, (FrostTypographySp.CAPTION * textScale).coerceIn(9.5f, 13.5f))
        }

        val controlsEnabled = media.hasActiveSession
        val activeTint = ColorStateList.valueOf(theme.textColor)
        val mutedTint = ColorStateList.valueOf(ColorUtils.setAlphaComponent(theme.textSecondaryColor, 130))

        binding.btnControlMediaPrev.apply {
            isEnabled = controlsEnabled && media.canSkipPrevious
            imageTintList = if (isEnabled) activeTint else mutedTint
        }
        binding.btnControlMediaPlayPause.apply {
            isEnabled = controlsEnabled
            setImageResource(if (media.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
            imageTintList = if (controlsEnabled) ColorStateList.valueOf(theme.accentColor) else mutedTint
        }
        binding.btnControlMediaNext.apply {
            isEnabled = controlsEnabled && media.canSkipNext
            imageTintList = if (isEnabled) activeTint else mutedTint
        }
    }

    private fun styleToggleTile(
        container: LinearLayout,
        icon: ImageView,
        label: TextView,
        active: Boolean,
        enabled: Boolean,
        theme: ResolvedFrostTheme,
        boldFace: Typeface,
        textScale: Float,
        cornerRadiusPx: Float
    ) {
        container.background = makeGlassInnerCard(theme, cornerRadiusPx, active = active)
        container.alpha = if (enabled) 1f else 0.48f
        container.isSelected = active

        val fgColor = if (active) theme.onAccentColor else theme.textColor
        icon.imageTintList = ColorStateList.valueOf(fgColor)
        label.setTextColor(fgColor)
        label.typeface = boldFace
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, (10.5f * textScale).coerceIn(9.5f, 13f))
    }

    private fun makeGlassInnerCard(
        theme: ResolvedFrostTheme,
        cornerRadiusPx: Float,
        active: Boolean
    ): GradientDrawable {
        val fillColor = if (active) {
            ColorUtils.setAlphaComponent(theme.accentColor, if (theme.isDark) 216 else 232)
        } else {
            val baseGlass = if (theme.isDark) Color.WHITE else 0xFF0A2444.toInt()
            ColorUtils.setAlphaComponent(baseGlass, if (theme.isDark) 28 else 22)
        }
        val strokeColor = if (active) {
            ColorUtils.setAlphaComponent(0xFFE6F4FF.toInt(), if (theme.isDark) 175 else 210)
        } else {
            ColorUtils.setAlphaComponent(
                if (theme.isDark) 0xFFC7E4FF.toInt() else 0xFF5FA5F2.toInt(),
                if (theme.isDark) 82 else 95
            )
        }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerRadiusPx
            setColor(fillColor)
            setStroke(dp(1), strokeColor)
        }
    }

    private fun updateBrightnessLabel(value: Int) {
        val pct = ((value.coerceIn(0, 255) / 255f) * 100f).roundToInt()
        binding.tvControlBrightnessPct.text = "$pct%"
    }

    private fun updateVolumeLabel(value: Int, maxVol: Int) {
        val safeMax = maxVol.coerceAtLeast(1)
        val pct = ((value.coerceIn(0, safeMax).toFloat() / safeMax) * 100f).roundToInt()
        binding.tvControlVolumePct.text = "$pct%"
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()

    companion object {
        fun showWriteSettingsRationaleDialog(context: Context, theme: ResolvedFrostTheme) {
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.control_write_settings_title)
                .setMessage(R.string.control_write_settings_message)
                .setPositiveButton(R.string.control_write_settings_open) { _, _ ->
                    try {
                        val intent = Intent(
                            Settings.ACTION_MANAGE_WRITE_SETTINGS,
                            Uri.parse("package:${context.packageName}")
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                    } catch (_: Throwable) {
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .showFrostThemed(theme)
        }

        fun showMediaAccessGuidanceDialog(context: Context, theme: ResolvedFrostTheme) {
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.control_media_access_title)
                .setMessage(R.string.control_media_access_message)
                .setPositiveButton(R.string.control_media_access_open_listener) { _, _ ->
                    try {
                        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                    } catch (_: Throwable) {
                    }
                }
                .setNeutralButton(R.string.control_media_access_open_app_info) { _, _ ->
                    try {
                        val intent = Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${context.packageName}")
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                    } catch (_: Throwable) {
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .showFrostThemed(theme)
        }
    }
}
