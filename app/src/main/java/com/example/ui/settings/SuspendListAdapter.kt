package com.example.ui.settings

import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.cache.AppIconCache
import com.example.data.db.AppEntryEntity
import com.example.data.prefs.DefaultSuspendTiming
import com.example.data.prefs.SuspendCommandMethod
import com.example.databinding.ItemSuspendAppBinding
import com.example.theme.ResolvedFrostTheme
import com.example.ui.util.AppStateStyler
import com.example.ui.util.BlurHelper
import com.example.ui.util.GlassSurfaceTier

data class SuspendRowItem(
    val entry: AppEntryEntity,
    val isSelectionMode: Boolean,
    val isSelected: Boolean
)

class SuspendListAdapter(
    private val iconCache: AppIconCache,
    private val globalMethodProvider: () -> SuspendCommandMethod,
    private val globalTimingProvider: () -> DefaultSuspendTiming,
    private val globalCustomSecondsProvider: () -> Int
) : ListAdapter<SuspendRowItem, SuspendListAdapter.SuspendViewHolder>(DiffCallback) {

    companion object {
        const val PAYLOAD_ICON_READY = "payload_suspend_icon_ready"
        const val PAYLOAD_THEME_CHANGED = "payload_suspend_theme_changed"
    }

    class ListenerHolder {
        var onPickMode: ((AppEntryEntity) -> Unit)? = null
        var onPickTiming: ((AppEntryEntity) -> Unit)? = null
        var onToggleKeepAlive: ((AppEntryEntity, Boolean) -> Unit)? = null
        var onRemove: ((AppEntryEntity) -> Unit)? = null
        var onToggleSelection: ((AppEntryEntity) -> Unit)? = null
        var onLongPressSelect: ((AppEntryEntity) -> Unit)? = null
    }

    val listeners = ListenerHolder()

    @Volatile
    private var currentTheme: ResolvedFrostTheme = ResolvedFrostTheme()

    fun clearListeners() {
        listeners.onPickMode = null
        listeners.onPickTiming = null
        listeners.onToggleKeepAlive = null
        listeners.onRemove = null
        listeners.onToggleSelection = null
        listeners.onLongPressSelect = null
    }

    fun updateTheme(theme: ResolvedFrostTheme, recyclerView: RecyclerView? = null) {
        if (currentTheme == theme) return
        currentTheme = theme
        val notify = Runnable {
            val count = currentList.size
            if (count > 0) {
                notifyItemRangeChanged(0, count, PAYLOAD_THEME_CHANGED)
            }
        }
        if (recyclerView != null && recyclerView.isComputingLayout) {
            recyclerView.post(notify)
        } else {
            notify.run()
        }
    }

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long =
        currentList.getOrNull(position)?.entry?.packageName?.hashCode()?.toLong()
            ?: RecyclerView.NO_ID

    fun notifyBatchReady(readyPackages: Set<String>, recyclerView: RecyclerView? = null) {
        if (readyPackages.isEmpty()) return
        val dispatch = Runnable {
            val snapshot = currentList.toList()
            for (index in snapshot.indices) {
                val pkg = snapshot.getOrNull(index)?.entry?.packageName ?: continue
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

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SuspendViewHolder {
        val binding = ItemSuspendAppBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return SuspendViewHolder(
            binding = binding,
            iconCache = iconCache,
            globalMethodProvider = globalMethodProvider,
            globalTimingProvider = globalTimingProvider,
            globalCustomSecondsProvider = globalCustomSecondsProvider
        )
    }

    override fun onBindViewHolder(holder: SuspendViewHolder, position: Int) {
        val item = currentList.getOrNull(position) ?: return
        holder.bind(item, listeners, currentTheme)
    }

    override fun onBindViewHolder(
        holder: SuspendViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        val item = currentList.getOrNull(position) ?: return
        when {
            payloads.isNotEmpty() && payloads.all { it == PAYLOAD_ICON_READY } -> {
                holder.bindIconOnly(item.entry, listeners, currentTheme)
            }
            payloads.isNotEmpty() && payloads.all { it == PAYLOAD_THEME_CHANGED } -> {
                holder.applyTheme(currentTheme)
            }
            else -> super.onBindViewHolder(holder, position, payloads)
        }
    }

    override fun onViewRecycled(holder: SuspendViewHolder) {
        holder.unbind()
        super.onViewRecycled(holder)
    }

    class SuspendViewHolder(
        private val binding: ItemSuspendAppBinding,
        private val iconCache: AppIconCache,
        private val globalMethodProvider: () -> SuspendCommandMethod,
        private val globalTimingProvider: () -> DefaultSuspendTiming,
        private val globalCustomSecondsProvider: () -> Int
    ) : RecyclerView.ViewHolder(binding.root) {

        private var boundItem: SuspendRowItem? = null
        private var currentListeners: ListenerHolder? = null
        private var suppressSwitchCallback = false
        private var appliedThemeSignature: Int = 0

        init {
            binding.rowSuspendRoot.setOnClickListener {
                val item = boundItem ?: return@setOnClickListener
                if (item.isSelectionMode) {
                    currentListeners?.onToggleSelection?.invoke(item.entry)
                }
            }
            binding.rowSuspendRoot.setOnLongClickListener {
                val item = boundItem ?: return@setOnLongClickListener true
                currentListeners?.onLongPressSelect?.invoke(item.entry)
                true
            }
            binding.cbSelectSuspendApp.setOnClickListener {
                val item = boundItem ?: return@setOnClickListener
                currentListeners?.onToggleSelection?.invoke(item.entry)
            }
            binding.chipAppMode.setOnClickListener {
                val entry = boundItem?.entry ?: return@setOnClickListener
                currentListeners?.onPickMode?.invoke(entry)
            }
            binding.chipAppTiming.setOnClickListener {
                val entry = boundItem?.entry ?: return@setOnClickListener
                currentListeners?.onPickTiming?.invoke(entry)
            }
            binding.btnRemoveSuspendApp.setOnClickListener {
                val entry = boundItem?.entry ?: return@setOnClickListener
                currentListeners?.onRemove?.invoke(entry)
            }
            binding.switchKeepAliveException.setOnCheckedChangeListener { _, isChecked ->
                if (!suppressSwitchCallback) {
                    val entry = boundItem?.entry ?: return@setOnCheckedChangeListener
                    currentListeners?.onToggleKeepAlive?.invoke(entry, isChecked)
                }
            }
        }

        fun bind(item: SuspendRowItem, holderListeners: ListenerHolder, theme: ResolvedFrostTheme) {
            boundItem = item
            currentListeners = holderListeners
            val app = item.entry

            binding.tvSuspendAppName.text = app.label
            binding.ivSuspendFrozenDot.visibility = if (app.isSuspended) View.VISIBLE else View.GONE
            applyTheme(theme)
            AppStateStyler.applyIconState(
                iconView = binding.ivSuspendAppIcon,
                labelView = binding.tvSuspendAppName,
                state = AppStateStyler.stateForApp(isSuspended = app.isSuspended),
                theme = theme
            )
            iconCache.bindIcon(binding.ivSuspendAppIcon, app.packageName)

            binding.cbSelectSuspendApp.visibility =
                if (item.isSelectionMode) View.VISIBLE else View.GONE
            binding.cbSelectSuspendApp.isChecked = item.isSelected
            binding.rowSuspendRoot.isActivated = item.isSelected

            val modeText = when (app.freezeModeOverride) {
                0 -> "Modo: Congelar"
                1 -> "Modo: Suspender"
                else -> {
                    val gm = globalMethodProvider()
                    if (gm == SuspendCommandMethod.PM_DISABLE) {
                        "Modo: Global (Congelar)"
                    } else {
                        "Modo: Global (Suspender)"
                    }
                }
            }

            val timingText = when (app.suspendModeOverride) {
                -1 -> {
                    val g = globalTimingProvider()
                    if (g == DefaultSuspendTiming.CUSTOM) {
                        "Tiempo: Global (${globalCustomSecondsProvider()}s)"
                    } else {
                        "Tiempo: Global (${g.labelEs})"
                    }
                }
                DefaultSuspendTiming.CUSTOM.code -> "Tiempo: ${app.customDelaySeconds}s"
                else -> "Tiempo: ${DefaultSuspendTiming.fromCode(app.suspendModeOverride).labelEs}"
            }

            binding.chipAppMode.text = modeText
            binding.chipAppTiming.text = timingText

            suppressSwitchCallback = true
            binding.switchKeepAliveException.isChecked = app.keepAliveException
            suppressSwitchCallback = false
        }

        fun bindIconOnly(app: AppEntryEntity, holderListeners: ListenerHolder, theme: ResolvedFrostTheme) {
            currentListeners = holderListeners
            applyTheme(theme)
            iconCache.bindIcon(binding.ivSuspendAppIcon, app.packageName)
        }

        fun applyTheme(theme: ResolvedFrostTheme) {
            var sig = theme.cardSurfaceColor
            sig = sig * 31 + theme.settingsAlpha
            sig = sig * 31 + theme.folderCornerRadiusDp.toBits()
            sig = sig * 31 + theme.textColor
            sig = sig * 31 + theme.iconCornerRadiusDp.toBits()
            sig = sig * 31 + (theme.typeface?.hashCode() ?: 0)
            sig = sig * 31 + if (theme.isDark) 1 else 0
            sig = sig * 31 + theme.glassGrainAlpha.toBits()
            if (appliedThemeSignature == sig) return
            appliedThemeSignature = sig

            BlurHelper.applyThemedSurfaceCard(
                view = binding.rowSuspendRoot,
                surfaceColor = theme.cardSurfaceColor,
                outlineColor = theme.outlineColor,
                cornerRadiusDp = theme.folderCornerRadiusDp.coerceAtMost(24f),
                alpha = theme.settingsAlpha,
                isDark = theme.isDark,
                tier = GlassSurfaceTier.BASE,
                glassGrainAlpha = theme.glassGrainAlpha
            )
            binding.tvSuspendAppName.setTextColor(theme.textColor)
            binding.tvSuspendAppName.typeface = theme.typeface ?: Typeface.DEFAULT_BOLD
            iconCache.applyIconCornerOutline(binding.ivSuspendAppIcon, theme.iconCornerRadiusDp)
        }

        fun unbind() {
            boundItem = null
            currentListeners = null
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<SuspendRowItem>() {
        override fun areItemsTheSame(oldItem: SuspendRowItem, newItem: SuspendRowItem): Boolean =
            oldItem.entry.packageName == newItem.entry.packageName

        override fun areContentsTheSame(oldItem: SuspendRowItem, newItem: SuspendRowItem): Boolean =
            oldItem == newItem
    }
}
