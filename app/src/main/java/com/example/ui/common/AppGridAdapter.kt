package com.example.ui.common

import android.content.res.ColorStateList
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Typeface
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.cache.AppIconCache
import com.example.data.db.AppEntryEntity
import com.example.databinding.ItemAppGridBinding
import com.example.theme.ResolvedFrostTheme

class AppGridAdapter(
    private val iconCache: AppIconCache
) : ListAdapter<AppEntryEntity, AppGridAdapter.AppViewHolder>(DiffCallback) {

    companion object {
        const val PAYLOAD_ICON_READY = "payload_icon_ready"
        const val PAYLOAD_THEME_CHANGED = "payload_app_theme_changed"
        private const val BASE_LABEL_SP = 12f
    }

    class ListenerHolder {
        var onAppClick: ((AppEntryEntity, View) -> Unit)? = null
        var onAppLongClick: ((AppEntryEntity, View) -> Unit)? = null
    }

    private val listenerHolder = ListenerHolder()

    @Volatile
    private var currentTheme: ResolvedFrostTheme = ResolvedFrostTheme()
    private var liveReorderList: MutableList<AppEntryEntity>? = null

    var onAppClickListener: ((AppEntryEntity, View) -> Unit)?
        get() = listenerHolder.onAppClick
        set(value) {
            listenerHolder.onAppClick = value
        }

    var onAppLongClickListener: ((AppEntryEntity, View) -> Unit)?
        get() = listenerHolder.onAppLongClick
        set(value) {
            listenerHolder.onAppLongClick = value
        }

    fun clearListeners() {
        listenerHolder.onAppClick = null
        listenerHolder.onAppLongClick = null
    }

    fun getItemAt(position: Int): AppEntryEntity? {
        val list = liveReorderList ?: currentList
        return list.getOrNull(position)
    }

    fun positionOfPackage(packageName: String): Int {
        val list = liveReorderList ?: currentList
        return list.indexOfFirst { it.packageName == packageName }
    }

    fun beginLiveReorder() {
        if (liveReorderList == null) {
            liveReorderList = currentList.toMutableList()
        }
    }

    fun moveLiveReorderItem(fromPos: Int, toPos: Int): Boolean {
        val list = liveReorderList ?: return false
        if (fromPos !in list.indices || toPos !in list.indices || fromPos == toPos) return false
        val moved = list.removeAt(fromPos)
        list.add(toPos, moved)
        notifyItemMoved(fromPos, toPos)
        return true
    }

    fun finishLiveReorder(commit: Boolean): List<AppEntryEntity>? {
        val list = liveReorderList ?: return null
        val snapshot = list.toList()
        liveReorderList = null
        if (commit) {
            submitList(snapshot)
            return snapshot
        } else {
            submitList(currentList.toList())
            notifyDataSetChanged()
            return null
        }
    }

    fun updateTheme(theme: ResolvedFrostTheme, recyclerView: RecyclerView? = null) {
        if (currentTheme == theme) return
        currentTheme = theme
        iconCache.updatePlaceholderCornerRadiusDp(theme.iconCornerRadiusDp)
        val notify = Runnable {
            val count = itemCount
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

    private val suspendedFilter = ColorMatrixColorFilter(
        ColorMatrix().apply { setSaturation(0.18f) }
    )

    init {
        setHasStableIds(true)
    }

    override fun getItemCount(): Int = liveReorderList?.size ?: super.getItemCount()

    override fun getItemId(position: Int): Long {
        val list = liveReorderList ?: currentList
        return list.getOrNull(position)?.packageName?.hashCode()?.toLong() ?: RecyclerView.NO_ID
    }

    fun notifyBatchReady(readyPackages: Set<String>, recyclerView: RecyclerView? = null) {
        if (readyPackages.isEmpty()) return
        val dispatch = Runnable {
            val activeList = liveReorderList ?: currentList
            val snapshot = activeList.toList()
            for (index in snapshot.indices) {
                val pkg = snapshot.getOrNull(index)?.packageName ?: continue
                if (readyPackages.contains(pkg) && index < activeList.size) {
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

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder {
        val binding = ItemAppGridBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return AppViewHolder(binding, iconCache, suspendedFilter)
    }

    override fun onBindViewHolder(holder: AppViewHolder, position: Int) {
        val list = liveReorderList ?: currentList
        val item = list.getOrNull(position) ?: return
        holder.bind(item, listenerHolder, currentTheme)
    }

    override fun onBindViewHolder(
        holder: AppViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        val list = liveReorderList ?: currentList
        val item = list.getOrNull(position) ?: return
        when {
            payloads.isNotEmpty() && payloads.all { it == PAYLOAD_ICON_READY } -> {
                holder.bindIconOnly(item, listenerHolder, currentTheme)
            }
            payloads.isNotEmpty() && payloads.all { it == PAYLOAD_THEME_CHANGED } -> {
                holder.applyTheme(currentTheme)
                holder.bindIconOnly(item, listenerHolder, currentTheme)
            }
            else -> super.onBindViewHolder(holder, position, payloads)
        }
    }

    override fun onViewRecycled(holder: AppViewHolder) {
        holder.unbind()
        super.onViewRecycled(holder)
    }

    /**
     * ViewHolder estático (no inner class) que nunca captura Fragment, Activity ni Adapter.
     * Lee el listener actual de `listenerHolder` en el momento del clic y lo limpia en unbind().
     */
    class AppViewHolder(
        private val binding: ItemAppGridBinding,
        private val iconCache: AppIconCache,
        private val suspendedFilter: ColorMatrixColorFilter
    ) : RecyclerView.ViewHolder(binding.root) {

        private var boundApp: AppEntryEntity? = null
        private var currentListeners: ListenerHolder? = null
        private var lastLabel: String? = null
        private var lastSuspendedState: Boolean? = null
        private var appliedThemeSignature: Int = 0

        init {
            binding.root.setOnClickListener { view ->
                val app = boundApp ?: return@setOnClickListener
                currentListeners?.onAppClick?.invoke(app, view)
            }
            binding.root.setOnLongClickListener { view ->
                val app = boundApp ?: return@setOnLongClickListener true
                currentListeners?.onAppLongClick?.invoke(app, view)
                true
            }
        }

        fun bind(app: AppEntryEntity, listeners: ListenerHolder, theme: ResolvedFrostTheme) {
            boundApp = app
            currentListeners = listeners

            if (lastLabel != app.label) {
                binding.tvAppLabel.text = app.label
                lastLabel = app.label
            }

            if (lastSuspendedState != app.isSuspended) {
                lastSuspendedState = app.isSuspended
                if (app.isSuspended) {
                    binding.ivAppIcon.colorFilter = suspendedFilter
                    binding.ivAppIcon.alpha = 0.60f
                    binding.tvAppLabel.alpha = 0.72f
                    binding.ivSuspendedBadge.visibility = View.VISIBLE
                    binding.root.contentDescription = "${app.label}, congelada"
                } else {
                    binding.ivAppIcon.clearColorFilter()
                    binding.ivAppIcon.alpha = 1.0f
                    binding.tvAppLabel.alpha = 1.0f
                    binding.ivSuspendedBadge.visibility = View.GONE
                    binding.root.contentDescription = app.label
                }
            }

            applyTheme(theme)
            iconCache.bindIcon(binding.ivAppIcon, app.packageName)
        }

        fun bindIconOnly(app: AppEntryEntity, listeners: ListenerHolder, theme: ResolvedFrostTheme) {
            boundApp = app
            currentListeners = listeners
            applyTheme(theme)
            iconCache.bindIcon(binding.ivAppIcon, app.packageName)
        }

        fun applyTheme(theme: ResolvedFrostTheme) {
            val sig = (theme.textColor * 31 + theme.textScale.toBits()) * 31 +
                theme.iconCornerRadiusDp.toBits() * 31 +
                (theme.typeface?.hashCode() ?: 0) * 31 +
                theme.accentColor
            if (appliedThemeSignature == sig) return
            appliedThemeSignature = sig

            binding.tvAppLabel.setTextColor(theme.textColor)
            binding.tvAppLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, BASE_LABEL_SP * theme.textScale)
            binding.tvAppLabel.typeface = theme.typeface ?: Typeface.DEFAULT
            binding.ivSuspendedBadge.imageTintList = ColorStateList.valueOf(theme.accentColor)
            iconCache.applyIconCornerOutline(binding.ivAppIcon, theme.iconCornerRadiusDp)
        }

        fun unbind() {
            boundApp = null
            currentListeners = null
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<AppEntryEntity>() {
        override fun areItemsTheSame(oldItem: AppEntryEntity, newItem: AppEntryEntity): Boolean =
            oldItem.packageName == newItem.packageName

        override fun areContentsTheSame(oldItem: AppEntryEntity, newItem: AppEntryEntity): Boolean =
            oldItem == newItem
    }
}
