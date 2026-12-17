package com.example.ui.optimization

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.cache.AppIconCache
import com.example.databinding.ItemOptActiveRowBinding
import com.example.databinding.ItemOptBootRowBinding
import com.example.databinding.ItemOptFrozenRowBinding
import com.example.databinding.ItemOptSectionHeaderBinding
import com.example.databinding.ItemOptStatusBannerBinding
import com.example.databinding.ItemOptSummaryCardBinding
import com.example.monitor.BatteryTelemetry
import com.example.monitor.BootReceiverEntry
import com.example.monitor.DailyFreedRamPoint
import com.example.monitor.MemoryTelemetry
import com.example.monitor.StorageTelemetry
import com.example.monitor.SystemTelemetryProvider
import com.example.theme.ResolvedFrostTheme
import com.example.ui.util.AppStateStyler
import com.example.ui.util.BlurHelper
import com.example.ui.util.GlassSurfaceTier
import com.example.ui.util.concentricInnerRadiusDp
import java.util.Date

sealed class OptRow {
    abstract val stableId: Long

    data class SummaryRow(
        val memory: MemoryTelemetry,
        val storage: StorageTelemetry,
        val battery: BatteryTelemetry,
        val freedTodayKb: Long,
        val last7Days: List<DailyFreedRamPoint>,
        val total7DaysKb: Long,
        val hasPrivilegedExecutor: Boolean
    ) : OptRow() {
        override val stableId: Long = 1L
    }

    data class SectionHeaderRow(
        val sectionId: String,
        val title: String,
        val subtitle: String,
        val warningText: String? = null,
        val primaryActionLabel: String? = null,
        val primaryEnabled: Boolean = true,
        val secondaryActionLabel: String? = null,
        val secondaryEnabled: Boolean = true
    ) : OptRow() {
        override val stableId: Long = ("hdr_$sectionId").hashCode().toLong()
    }

    data class StatusBannerRow(
        val bannerId: String,
        val message: String,
        val isLoading: Boolean = false,
        val isWarning: Boolean = false
    ) : OptRow() {
        override val stableId: Long = ("banner_$bannerId").hashCode().toLong()
    }

    data class FrozenAppRow(
        val packageName: String,
        val label: String,
        val isFrozenNow: Boolean,
        val frozenAtMs: Long,
        val inFlight: Boolean = false
    ) : OptRow() {
        override val stableId: Long = ("frozen_$packageName").hashCode().toLong()
    }

    data class ActiveAppRow(
        val packageName: String,
        val label: String,
        val pids: List<Int>,
        val pssKb: Long,
        val inFlight: Boolean = false
    ) : OptRow() {
        override val stableId: Long = ("active_$packageName").hashCode().toLong()
    }

    data class BootReceiverRow(
        val entry: BootReceiverEntry,
        val isPrivilegeAvailable: Boolean,
        val inFlight: Boolean = false
    ) : OptRow() {
        override val stableId: Long = ("boot_${entry.componentFlattened}").hashCode().toLong()
    }
}

class OptimizationCenterAdapter(
    private val iconCache: AppIconCache
) : ListAdapter<OptRow, RecyclerView.ViewHolder>(DiffCallback) {

    companion object {
        private const val TYPE_SUMMARY = 1
        private const val TYPE_SECTION_HEADER = 2
        private const val TYPE_STATUS_BANNER = 3
        private const val TYPE_FROZEN_APP = 4
        private const val TYPE_ACTIVE_APP = 5
        private const val TYPE_BOOT_RECEIVER = 6

        const val PAYLOAD_ICON_READY = "opt_payload_icon_ready"
        const val PAYLOAD_THEME_CHANGED = "opt_payload_theme_changed"
    }

    class ListenerHolder {
        var onFreezeUnfrozenNow: (() -> Unit)? = null
        var onUnsuspendAll: (() -> Unit)? = null
        var onToggleFrozenApp: ((OptRow.FrozenAppRow) -> Unit)? = null
        var onFreezeActiveApp: ((OptRow.ActiveAppRow) -> Unit)? = null
        var onToggleBootReceiver: ((BootReceiverEntry, Boolean) -> Unit)? = null
        var onRestoreAllBootReceivers: (() -> Unit)? = null
    }

    val listeners = ListenerHolder()

    @Volatile
    private var currentTheme: ResolvedFrostTheme = ResolvedFrostTheme()

    init {
        setHasStableIds(true)
    }

    fun clearListeners() {
        listeners.onFreezeUnfrozenNow = null
        listeners.onUnsuspendAll = null
        listeners.onToggleFrozenApp = null
        listeners.onFreezeActiveApp = null
        listeners.onToggleBootReceiver = null
        listeners.onRestoreAllBootReceivers = null
    }

    fun updateTheme(theme: ResolvedFrostTheme, recyclerView: RecyclerView? = null) {
        if (currentTheme == theme) return
        currentTheme = theme
        val notify = Runnable {
            if (currentList.isNotEmpty()) {
                notifyItemRangeChanged(0, currentList.size, PAYLOAD_THEME_CHANGED)
            }
        }
        if (recyclerView != null && recyclerView.isComputingLayout) {
            recyclerView.post(notify)
        } else {
            notify.run()
        }
    }

    fun notifyBatchReady(readyPackages: Set<String>, recyclerView: RecyclerView? = null) {
        if (readyPackages.isEmpty()) return
        val dispatch = Runnable {
            val snapshot = currentList.toList()
            for (index in snapshot.indices) {
                val pkg = when (val item = snapshot[index]) {
                    is OptRow.FrozenAppRow -> item.packageName
                    is OptRow.ActiveAppRow -> item.packageName
                    is OptRow.BootReceiverRow -> item.entry.packageName
                    else -> null
                } ?: continue
                if (readyPackages.contains(pkg) && index < currentList.size) {
                    notifyItemChanged(index, PAYLOAD_ICON_READY)
                }
            }
        }
        if (recyclerView != null) {
            recyclerView.post(dispatch)
        } else {
            dispatch.run()
        }
    }

    override fun getItemId(position: Int): Long =
        currentList.getOrNull(position)?.stableId ?: RecyclerView.NO_ID

    override fun getItemViewType(position: Int): Int = when (currentList[position]) {
        is OptRow.SummaryRow -> TYPE_SUMMARY
        is OptRow.SectionHeaderRow -> TYPE_SECTION_HEADER
        is OptRow.StatusBannerRow -> TYPE_STATUS_BANNER
        is OptRow.FrozenAppRow -> TYPE_FROZEN_APP
        is OptRow.ActiveAppRow -> TYPE_ACTIVE_APP
        is OptRow.BootReceiverRow -> TYPE_BOOT_RECEIVER
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_SUMMARY -> SummaryViewHolder(ItemOptSummaryCardBinding.inflate(inflater, parent, false))
            TYPE_SECTION_HEADER -> SectionHeaderViewHolder(ItemOptSectionHeaderBinding.inflate(inflater, parent, false))
            TYPE_STATUS_BANNER -> StatusBannerViewHolder(ItemOptStatusBannerBinding.inflate(inflater, parent, false))
            TYPE_FROZEN_APP -> FrozenViewHolder(ItemOptFrozenRowBinding.inflate(inflater, parent, false), iconCache)
            TYPE_ACTIVE_APP -> ActiveViewHolder(ItemOptActiveRowBinding.inflate(inflater, parent, false), iconCache)
            TYPE_BOOT_RECEIVER -> BootViewHolder(ItemOptBootRowBinding.inflate(inflater, parent, false), iconCache)
            else -> throw IllegalArgumentException("Unknown viewType=$viewType")
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = currentList[position]) {
            is OptRow.SummaryRow -> (holder as SummaryViewHolder).bind(row, currentTheme)
            is OptRow.SectionHeaderRow -> (holder as SectionHeaderViewHolder).bind(row, listeners, currentTheme)
            is OptRow.StatusBannerRow -> (holder as StatusBannerViewHolder).bind(row, currentTheme)
            is OptRow.FrozenAppRow -> (holder as FrozenViewHolder).bind(row, listeners, currentTheme)
            is OptRow.ActiveAppRow -> (holder as ActiveViewHolder).bind(row, listeners, currentTheme)
            is OptRow.BootReceiverRow -> (holder as BootViewHolder).bind(row, listeners, currentTheme)
        }
    }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.isEmpty()) {
            onBindViewHolder(holder, position)
            return
        }
        val row = currentList.getOrNull(position) ?: return
        when {
            payloads.all { it == PAYLOAD_ICON_READY } -> {
                when (holder) {
                    is FrozenViewHolder -> (row as? OptRow.FrozenAppRow)?.let { holder.bindIcon(it.packageName) }
                    is ActiveViewHolder -> (row as? OptRow.ActiveAppRow)?.let { holder.bindIcon(it.packageName) }
                    is BootViewHolder -> (row as? OptRow.BootReceiverRow)?.let { holder.bindIcon(it.entry.packageName) }
                }
            }
            payloads.all { it == PAYLOAD_THEME_CHANGED } -> {
                when (holder) {
                    is SummaryViewHolder -> (row as? OptRow.SummaryRow)?.let { holder.bind(it, currentTheme) }
                    is SectionHeaderViewHolder -> (row as? OptRow.SectionHeaderRow)?.let {
                        holder.bind(it, listeners, currentTheme)
                    }
                    is StatusBannerViewHolder -> (row as? OptRow.StatusBannerRow)?.let { holder.bind(it, currentTheme) }
                    is FrozenViewHolder -> (row as? OptRow.FrozenAppRow)?.let {
                        holder.bind(it, listeners, currentTheme)
                    }
                    is ActiveViewHolder -> (row as? OptRow.ActiveAppRow)?.let {
                        holder.bind(it, listeners, currentTheme)
                    }
                    is BootViewHolder -> (row as? OptRow.BootReceiverRow)?.let {
                        holder.bind(it, listeners, currentTheme)
                    }
                }
            }
            else -> onBindViewHolder(holder, position)
        }
    }

    class SummaryViewHolder(
        private val binding: ItemOptSummaryCardBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(row: OptRow.SummaryRow, theme: ResolvedFrostTheme) {
            BlurHelper.applyGlassSurface(
                view = binding.cardOptSummary,
                theme = theme,
                cornerRadiusDp = theme.folderCornerRadiusDp,
                alpha = theme.settingsAlpha,
                shadowElevationDp = 4f,
                tier = GlassSurfaceTier.BASE
            )
            val innerRadius = concentricInnerRadiusDp(theme.folderCornerRadiusDp, 16f).coerceAtLeast(10f)
            val innerAlpha = maxOf(theme.settingsAlpha, 190).coerceIn(0, 255)
            listOf(
                binding.tileRam,
                binding.tileFreedToday,
                binding.tileBattery,
                binding.tileStorage
            ).forEach { tile ->
                BlurHelper.applyThemedSurfaceCard(
                    view = tile,
                    surfaceColor = theme.surfaceColor,
                    outlineColor = theme.outlineColor,
                    cornerRadiusDp = innerRadius,
                    alpha = innerAlpha,
                    borderWidthDp = 1f,
                    isDark = theme.isDark
                )
            }

            val regularTf = theme.typeface ?: Typeface.DEFAULT
            val boldTf = theme.typeface ?: Typeface.DEFAULT_BOLD
            val accentTint = ColorStateList.valueOf(theme.accentColor)
            val trackTint = ColorStateList.valueOf(
                ColorUtils.setAlphaComponent(theme.outlineColor, if (theme.isDark) 75 else 95)
            )

            binding.tvOptSummaryHeader.setTextColor(theme.accentColor)
            binding.tvOptSummaryHeader.typeface = boldTf

            listOf(
                binding.tvRamLabel,
                binding.tvFreedTodayLabel,
                binding.tvBatteryLabel,
                binding.tvStorageLabel,
                binding.tvBatteryCurrent
            ).forEach {
                it.setTextColor(theme.textSecondaryColor)
                it.typeface = regularTf
            }

            listOf(
                binding.tvRamValue,
                binding.tvBatteryValue,
                binding.tvStorageValue,
                binding.tvChartTitle
            ).forEach {
                it.setTextColor(theme.textColor)
                it.typeface = boldTf
            }

            binding.tvFreedTodayValue.setTextColor(theme.accentColor)
            binding.tvFreedTodayValue.typeface = boldTf
            binding.tvChartTotal7d.setTextColor(theme.accentColor)
            binding.tvChartTotal7d.typeface = boldTf

            binding.progressRamFree.progressTintList = accentTint
            binding.progressRamFree.progressBackgroundTintList = trackTint
            binding.progressStorageFree.progressTintList = accentTint
            binding.progressStorageFree.progressBackgroundTintList = trackTint

            val ramSummary = if (row.memory.totalMb > 0L) {
                "${row.memory.freeSummaryShort()} ${row.memory.formatTotalMb()}".trim()
            } else {
                "—"
            }
            binding.tvRamValue.text = ramSummary
            binding.progressRamFree.progress = row.memory.freePercent

            binding.tvFreedTodayValue.text = if (row.hasPrivilegedExecutor || row.freedTodayKb > 0L) {
                SystemTelemetryProvider.formatKb(row.freedTodayKb)
            } else {
                "—"
            }

            binding.tvBatteryValue.text = row.battery.formatPercentAndState()
            binding.tvBatteryCurrent.text = row.battery.formatCurrentMa()

            val storageSummary = if (row.storage.totalBytes > 0L) {
                "${StorageTelemetry.formatBytes(row.storage.freeBytes)} ${row.storage.formatTotalSummary()}".trim()
            } else {
                "—"
            }
            binding.tvStorageValue.text = storageSummary
            binding.progressStorageFree.progress = row.storage.freePercent

            binding.tvChartTotal7d.text = binding.root.context.getString(
                R.string.optimization_freed_7d_total,
                SystemTelemetryProvider.formatKb(row.total7DaysKb)
            )
            binding.barChartFreedRam7d.applyTheme(
                accent = theme.accentColor,
                textPrimary = theme.textColor,
                textSecondary = theme.textSecondaryColor,
                outline = theme.outlineColor,
                typeface = theme.typeface
            )
            binding.barChartFreedRam7d.setData(row.last7Days)
        }

        private fun MemoryTelemetry.freeSummaryShort(): String {
            if (totalMb <= 0L) return "—"
            return if (freeMb >= 1024L) {
                String.format(java.util.Locale.US, "%.1f GB", freeMb / 1024.0)
            } else {
                "$freeMb MB"
            }
        }
    }

    class SectionHeaderViewHolder(
        private val binding: ItemOptSectionHeaderBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(
            row: OptRow.SectionHeaderRow,
            listeners: ListenerHolder,
            theme: ResolvedFrostTheme
        ) {
            BlurHelper.applyGlassSurface(
                view = binding.cardOptSectionHeader,
                theme = theme,
                cornerRadiusDp = theme.folderCornerRadiusDp,
                alpha = theme.settingsAlpha,
                shadowElevationDp = 4f,
                tier = GlassSurfaceTier.BASE
            )
            val innerRadius = concentricInnerRadiusDp(theme.folderCornerRadiusDp, 16f).coerceAtLeast(10f)
            val regularTf = theme.typeface ?: Typeface.DEFAULT
            val boldTf = theme.typeface ?: Typeface.DEFAULT_BOLD

            binding.tvSectionTitle.text = row.title
            binding.tvSectionTitle.setTextColor(theme.accentColor)
            binding.tvSectionTitle.typeface = boldTf

            binding.tvSectionSubtitle.text = row.subtitle
            binding.tvSectionSubtitle.setTextColor(theme.textSecondaryColor)
            binding.tvSectionSubtitle.typeface = regularTf

            if (!row.warningText.isNullOrBlank()) {
                binding.bannerSectionWarning.visibility = View.VISIBLE
                BlurHelper.applyThemedSurfaceCard(
                    view = binding.bannerSectionWarning,
                    surfaceColor = ColorUtils.blendARGB(
                        theme.surfaceColor,
                        0xFFFF9800.toInt(),
                        if (theme.isDark) 0.22f else 0.14f
                    ),
                    outlineColor = ColorUtils.setAlphaComponent(0xFFFFB74D.toInt(), 130),
                    cornerRadiusDp = innerRadius,
                    alpha = 225,
                    borderWidthDp = 1f,
                    isDark = theme.isDark
                )
                binding.tvSectionWarning.text = row.warningText
                binding.tvSectionWarning.setTextColor(theme.textColor)
                binding.tvSectionWarning.typeface = regularTf
            } else {
                binding.bannerSectionWarning.visibility = View.GONE
            }

            val hasPrimary = !row.primaryActionLabel.isNullOrBlank()
            val hasSecondary = !row.secondaryActionLabel.isNullOrBlank()
            binding.rowSectionActions.visibility = if (hasPrimary || hasSecondary) View.VISIBLE else View.GONE

            val tonalBg = ColorStateList.valueOf(
                ColorUtils.setAlphaComponent(theme.accentColor, if (theme.isDark) 44 else 32)
            )
            if (hasPrimary) {
                binding.btnSectionPrimary.visibility = View.VISIBLE
                binding.btnSectionPrimary.text = row.primaryActionLabel
                binding.btnSectionPrimary.isEnabled = row.primaryEnabled
                binding.btnSectionPrimary.typeface = boldTf
                binding.btnSectionPrimary.backgroundTintList = tonalBg
                binding.btnSectionPrimary.setTextColor(theme.textColor)
                binding.btnSectionPrimary.setOnClickListener {
                    when (row.sectionId) {
                        "frozen" -> listeners.onFreezeUnfrozenNow?.invoke()
                        "boot" -> listeners.onRestoreAllBootReceivers?.invoke()
                    }
                }
            } else {
                binding.btnSectionPrimary.visibility = View.GONE
                binding.btnSectionPrimary.setOnClickListener(null)
            }

            if (hasSecondary) {
                binding.btnSectionSecondary.visibility = View.VISIBLE
                binding.btnSectionSecondary.text = row.secondaryActionLabel
                binding.btnSectionSecondary.isEnabled = row.secondaryEnabled
                binding.btnSectionSecondary.typeface = boldTf
                binding.btnSectionSecondary.strokeColor = ColorStateList.valueOf(theme.outlineColor)
                binding.btnSectionSecondary.setTextColor(theme.textColor)
                binding.btnSectionSecondary.setOnClickListener {
                    if (row.sectionId == "frozen") {
                        listeners.onUnsuspendAll?.invoke()
                    }
                }
            } else {
                binding.btnSectionSecondary.visibility = View.GONE
                binding.btnSectionSecondary.setOnClickListener(null)
            }
        }
    }

    class StatusBannerViewHolder(
        private val binding: ItemOptStatusBannerBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(row: OptRow.StatusBannerRow, theme: ResolvedFrostTheme) {
            val tintSurface = if (row.isWarning) {
                ColorUtils.blendARGB(theme.cardSurfaceColor, 0xFFE65100.toInt(), if (theme.isDark) 0.18f else 0.10f)
            } else {
                theme.cardSurfaceColor
            }
            BlurHelper.applyThemedSurfaceCard(
                view = binding.cardOptStatus,
                surfaceColor = tintSurface,
                outlineColor = theme.outlineColor,
                cornerRadiusDp = theme.folderCornerRadiusDp.coerceAtMost(24f),
                alpha = theme.settingsAlpha,
                isDark = theme.isDark,
                tier = GlassSurfaceTier.BASE,
                glassGrainAlpha = theme.glassGrainAlpha
            )
            binding.pbOptStatus.visibility = if (row.isLoading) View.VISIBLE else View.GONE
            binding.pbOptStatus.indeterminateTintList = ColorStateList.valueOf(theme.accentColor)
            binding.tvOptStatusMessage.text = row.message
            binding.tvOptStatusMessage.setTextColor(theme.textSecondaryColor)
            binding.tvOptStatusMessage.typeface = theme.typeface ?: Typeface.DEFAULT
        }
    }

    class FrozenViewHolder(
        private val binding: ItemOptFrozenRowBinding,
        private val iconCache: AppIconCache
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(
            row: OptRow.FrozenAppRow,
            listeners: ListenerHolder,
            theme: ResolvedFrostTheme
        ) {
            BlurHelper.applyThemedSurfaceCard(
                view = binding.rowOptFrozenRoot,
                surfaceColor = theme.cardSurfaceColor,
                outlineColor = theme.outlineColor,
                cornerRadiusDp = theme.folderCornerRadiusDp.coerceAtMost(24f),
                alpha = theme.settingsAlpha,
                isDark = theme.isDark,
                tier = GlassSurfaceTier.BASE,
                glassGrainAlpha = theme.glassGrainAlpha
            )
            val regularTf = theme.typeface ?: Typeface.DEFAULT
            val boldTf = theme.typeface ?: Typeface.DEFAULT_BOLD
            val ctx = binding.root.context

            binding.tvOptFrozenLabel.text = row.label
            binding.tvOptFrozenLabel.setTextColor(theme.textColor)
            binding.tvOptFrozenLabel.typeface = boldTf

            binding.tvOptFrozenStatePill.text = if (row.isFrozenNow) {
                ctx.getString(R.string.optimization_frozen_state_frozen)
            } else {
                ctx.getString(R.string.optimization_frozen_state_unfrozen)
            }
            binding.tvOptFrozenStatePill.setTextColor(
                if (row.isFrozenNow) theme.accentColor else theme.textSecondaryColor
            )
            binding.tvOptFrozenStatePill.typeface = boldTf

            binding.tvOptFrozenSince.text = if (row.frozenAtMs > 0L) {
                val formatted = DateFormat.format("dd MMM, HH:mm", Date(row.frozenAtMs)).toString()
                ctx.getString(R.string.optimization_frozen_since, formatted)
            } else {
                ctx.getString(R.string.optimization_frozen_never)
            }
            binding.tvOptFrozenSince.setTextColor(theme.textSecondaryColor)
            binding.tvOptFrozenSince.typeface = regularTf

            AppStateStyler.applyIconState(
                iconView = binding.ivOptFrozenIcon,
                labelView = binding.tvOptFrozenLabel,
                state = AppStateStyler.stateForApp(isSuspended = row.isFrozenNow),
                theme = theme
            )
            iconCache.applyIconCornerOutline(binding.ivOptFrozenIcon, theme.iconCornerRadiusDp)
            bindIcon(row.packageName)

            val tonalBg = ColorStateList.valueOf(
                ColorUtils.setAlphaComponent(theme.accentColor, if (theme.isDark) 44 else 32)
            )
            binding.btnOptFrozenToggle.backgroundTintList = tonalBg
            binding.btnOptFrozenToggle.setTextColor(theme.textColor)
            binding.btnOptFrozenToggle.typeface = boldTf
            binding.btnOptFrozenToggle.text = if (row.isFrozenNow) {
                ctx.getString(R.string.optimization_frozen_action_unfreeze)
            } else {
                ctx.getString(R.string.optimization_frozen_action_freeze)
            }
            binding.btnOptFrozenToggle.contentDescription = "${binding.btnOptFrozenToggle.text} ${row.label}"
            binding.btnOptFrozenToggle.isEnabled = !row.inFlight
            binding.btnOptFrozenToggle.setOnClickListener {
                listeners.onToggleFrozenApp?.invoke(row)
            }
        }

        fun bindIcon(packageName: String) {
            iconCache.bindIcon(binding.ivOptFrozenIcon, packageName)
        }
    }

    class ActiveViewHolder(
        private val binding: ItemOptActiveRowBinding,
        private val iconCache: AppIconCache
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(
            row: OptRow.ActiveAppRow,
            listeners: ListenerHolder,
            theme: ResolvedFrostTheme
        ) {
            BlurHelper.applyThemedSurfaceCard(
                view = binding.rowOptActiveRoot,
                surfaceColor = theme.cardSurfaceColor,
                outlineColor = theme.outlineColor,
                cornerRadiusDp = theme.folderCornerRadiusDp.coerceAtMost(24f),
                alpha = theme.settingsAlpha,
                isDark = theme.isDark,
                tier = GlassSurfaceTier.BASE,
                glassGrainAlpha = theme.glassGrainAlpha
            )
            val regularTf = theme.typeface ?: Typeface.DEFAULT
            val boldTf = theme.typeface ?: Typeface.DEFAULT_BOLD
            val ctx = binding.root.context

            binding.tvOptActiveLabel.text = row.label
            binding.tvOptActiveLabel.setTextColor(theme.textColor)
            binding.tvOptActiveLabel.typeface = boldTf

            binding.tvOptActivePss.text = ctx.getString(
                R.string.optimization_active_pss_format,
                SystemTelemetryProvider.formatKb(row.pssKb)
            )
            binding.tvOptActivePss.setTextColor(theme.accentColor)
            binding.tvOptActivePss.typeface = boldTf

            val pidSummary = if (row.pids.isNotEmpty()) {
                " · PID ${row.pids.joinToString(",")}"
            } else {
                ""
            }
            binding.tvOptActivePackageMeta.text = "${row.packageName}$pidSummary"
            binding.tvOptActivePackageMeta.setTextColor(theme.textSecondaryColor)
            binding.tvOptActivePackageMeta.typeface = regularTf

            iconCache.applyIconCornerOutline(binding.ivOptActiveIcon, theme.iconCornerRadiusDp)
            bindIcon(row.packageName)

            val tonalBg = ColorStateList.valueOf(
                ColorUtils.setAlphaComponent(theme.accentColor, if (theme.isDark) 44 else 32)
            )
            binding.btnOptActiveFreeze.backgroundTintList = tonalBg
            binding.btnOptActiveFreeze.setTextColor(theme.textColor)
            binding.btnOptActiveFreeze.typeface = boldTf
            binding.btnOptActiveFreeze.contentDescription =
                "${ctx.getString(R.string.optimization_active_freeze_button)} ${row.label}"
            binding.btnOptActiveFreeze.isEnabled = !row.inFlight
            binding.btnOptActiveFreeze.setOnClickListener {
                listeners.onFreezeActiveApp?.invoke(row)
            }
        }

        fun bindIcon(packageName: String) {
            iconCache.bindIcon(binding.ivOptActiveIcon, packageName)
        }
    }

    class BootViewHolder(
        private val binding: ItemOptBootRowBinding,
        private val iconCache: AppIconCache
    ) : RecyclerView.ViewHolder(binding.root) {

        private var suppressCallback = false

        fun bind(
            row: OptRow.BootReceiverRow,
            listeners: ListenerHolder,
            theme: ResolvedFrostTheme
        ) {
            BlurHelper.applyThemedSurfaceCard(
                view = binding.rowOptBootRoot,
                surfaceColor = theme.cardSurfaceColor,
                outlineColor = theme.outlineColor,
                cornerRadiusDp = theme.folderCornerRadiusDp.coerceAtMost(24f),
                alpha = theme.settingsAlpha,
                isDark = theme.isDark,
                tier = GlassSurfaceTier.BASE,
                glassGrainAlpha = theme.glassGrainAlpha
            )
            val regularTf = theme.typeface ?: Typeface.DEFAULT
            val boldTf = theme.typeface ?: Typeface.DEFAULT_BOLD
            val ctx = binding.root.context
            val entry = row.entry

            val title = if (entry.isSystemApp) "${entry.appLabel} · Sistema" else entry.appLabel
            binding.tvOptBootAppLabel.text = title
            binding.tvOptBootAppLabel.setTextColor(theme.textColor)
            binding.tvOptBootAppLabel.typeface = boldTf

            binding.tvOptBootReceiverName.text = entry.shortReceiverName
            binding.tvOptBootReceiverName.setTextColor(theme.textSecondaryColor)
            binding.tvOptBootReceiverName.typeface = regularTf

            val stateLabel = if (entry.isEnabled) {
                ctx.getString(R.string.optimization_boot_state_enabled)
            } else {
                ctx.getString(R.string.optimization_boot_state_disabled, entry.componentFlattened)
            }
            binding.tvOptBootStateLabel.text = stateLabel
            binding.tvOptBootStateLabel.setTextColor(
                if (entry.isEnabled) theme.accentColor else theme.textSecondaryColor
            )
            binding.tvOptBootStateLabel.typeface = regularTf

            iconCache.applyIconCornerOutline(binding.ivOptBootIcon, theme.iconCornerRadiusDp)
            bindIcon(entry.packageName)

            val switchThumb = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(
                    if (theme.isDark) 0xFF0A121C.toInt() else 0xFFFFFFFF.toInt(),
                    ColorUtils.blendARGB(theme.textSecondaryColor, theme.surfaceColor, 0.25f)
                )
            )
            val switchTrack = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(
                    theme.accentColor,
                    ColorUtils.setAlphaComponent(theme.outlineColor, if (theme.isDark) 80 else 95)
                )
            )
            binding.switchOptBootEnabled.thumbTintList = switchThumb
            binding.switchOptBootEnabled.trackTintList = switchTrack
            binding.switchOptBootEnabled.contentDescription =
                "Inicio automático de ${entry.appLabel} (${entry.shortReceiverName})"

            suppressCallback = true
            binding.switchOptBootEnabled.setOnCheckedChangeListener(null)
            binding.switchOptBootEnabled.isChecked = entry.isEnabled
            binding.switchOptBootEnabled.isEnabled = row.isPrivilegeAvailable && !row.inFlight
            suppressCallback = false

            binding.switchOptBootEnabled.setOnCheckedChangeListener { _, isChecked ->
                if (!suppressCallback) {
                    listeners.onToggleBootReceiver?.invoke(entry, isChecked)
                }
            }
        }

        fun bindIcon(packageName: String) {
            iconCache.bindIcon(binding.ivOptBootIcon, packageName)
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<OptRow>() {
        override fun areItemsTheSame(oldItem: OptRow, newItem: OptRow): Boolean =
            oldItem.stableId == newItem.stableId

        override fun areContentsTheSame(oldItem: OptRow, newItem: OptRow): Boolean =
            oldItem == newItem
    }
}
