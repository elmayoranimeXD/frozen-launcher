package com.example.ui.home

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import com.example.R
import com.example.databinding.OverlayNoteEditorBinding
import com.example.theme.ResolvedFrostTheme
import com.example.ui.util.BlurHelper
import com.example.ui.util.MarkdownSpannableParser
import kotlin.math.max

/**
 * Editor a pantalla completa dentro de MainActivity (singleTask) para el widget de Notas (Markdown).
 */
class NoteEditorOverlayController(
    private val binding: OverlayNoteEditorBinding,
    private val onSaveMarkdown: (widgetId: String, markdown: String) -> Unit,
    private val onVisibilityChanged: (visible: Boolean) -> Unit
) {
    private var activeWidgetId: String? = null
    private var currentTheme: ResolvedFrostTheme = ResolvedFrostTheme()
    private var isPreviewMode: Boolean = false

    val isVisible: Boolean
        get() = binding.root.visibility == View.VISIBLE && activeWidgetId != null

    init {
        binding.btnNoteEditorCancel.setOnClickListener { close() }
        binding.btnNoteEditorSave.setOnClickListener { saveAndClose() }
        binding.btnNoteEditorPreviewToggle.setOnClickListener {
            setPreviewMode(!isPreviewMode)
        }

        binding.btnMdHeading.setOnClickListener { insertLinePrefix("# ") }
        binding.btnMdBold.setOnClickListener { wrapSelection("**", "**") }
        binding.btnMdItalic.setOnClickListener { wrapSelection("*", "*") }
        binding.btnMdList.setOnClickListener { insertLinePrefix("- ") }
        binding.btnMdQuote.setOnClickListener { insertLinePrefix("> ") }
        binding.btnMdCode.setOnClickListener { wrapSelection("`", "`") }

        binding.etNoteMarkdown.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                updateStatsLabel(s?.length ?: 0)
            }
        })

        applyTheme(currentTheme)
    }

    fun open(widgetId: String, initialMarkdown: String) {
        if (widgetId.isBlank()) return
        activeWidgetId = widgetId
        setPreviewMode(false)
        binding.etNoteMarkdown.setText(initialMarkdown)
        binding.etNoteMarkdown.setSelection(binding.etNoteMarkdown.text?.length ?: 0)
        updateStatsLabel(initialMarkdown.length)
        binding.root.visibility = View.VISIBLE
        onVisibilityChanged(true)
        binding.etNoteMarkdown.post {
            binding.etNoteMarkdown.requestFocus()
            val imm = binding.root.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(binding.etNoteMarkdown, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    fun close() {
        if (activeWidgetId == null && binding.root.visibility == View.GONE) return
        hideKeyboard()
        binding.etNoteMarkdown.clearFocus()
        activeWidgetId = null
        isPreviewMode = false
        binding.root.visibility = View.GONE
        onVisibilityChanged(false)
    }

    fun updateTheme(theme: ResolvedFrostTheme) {
        currentTheme = theme
        applyTheme(theme)
        if (isVisible && isPreviewMode) {
            renderPreview()
        }
    }

    private fun saveAndClose() {
        val wid = activeWidgetId ?: return
        val text = binding.etNoteMarkdown.text?.toString().orEmpty()
        onSaveMarkdown(wid, text)
        close()
    }

    private fun setPreviewMode(preview: Boolean) {
        isPreviewMode = preview
        if (preview) {
            hideKeyboard()
            renderPreview()
            binding.etNoteMarkdown.visibility = View.GONE
            binding.noteEditorToolbarScroll.visibility = View.GONE
            binding.svNotePreview.visibility = View.VISIBLE
            binding.btnNoteEditorPreviewToggle.setText(R.string.note_editor_edit)
        } else {
            binding.svNotePreview.visibility = View.GONE
            binding.etNoteMarkdown.visibility = View.VISIBLE
            binding.noteEditorToolbarScroll.visibility = View.VISIBLE
            binding.btnNoteEditorPreviewToggle.setText(R.string.note_editor_preview)
        }
    }

    private fun renderPreview() {
        val raw = binding.etNoteMarkdown.text?.toString().orEmpty()
        val spanned = MarkdownSpannableParser.parse(
            markdown = raw,
            textColor = currentTheme.textColor,
            secondaryTextColor = currentTheme.textSecondaryColor,
            accentColor = currentTheme.accentColor,
            density = binding.root.resources.displayMetrics.density
        )
        binding.tvNotePreview.text = spanned
    }

    private fun updateStatsLabel(charCount: Int) {
        binding.tvNoteEditorStats.text = "Markdown · $charCount caracteres"
    }

    private fun insertLinePrefix(prefix: String) {
        val et = binding.etNoteMarkdown
        val text = et.text ?: return
        val start = max(0, et.selectionStart)
        val lineStart = text.lastIndexOf('\n', max(0, start - 1)).let { if (it < 0) 0 else it + 1 }
        text.insert(lineStart, prefix)
        et.setSelection((start + prefix.length).coerceAtMost(text.length))
    }

    private fun wrapSelection(openToken: String, closeToken: String) {
        val et: EditText = binding.etNoteMarkdown
        val text = et.text ?: return
        val rawStart = max(0, et.selectionStart)
        val rawEnd = max(0, et.selectionEnd)
        val start = minOf(rawStart, rawEnd)
        val end = maxOf(rawStart, rawEnd)
        if (start == end) {
            text.insert(start, openToken + closeToken)
            et.setSelection((start + openToken.length).coerceAtMost(text.length))
        } else {
            text.insert(end, closeToken)
            text.insert(start, openToken)
            et.setSelection((end + openToken.length + closeToken.length).coerceAtMost(text.length))
        }
    }

    private fun applyTheme(theme: ResolvedFrostTheme) {
        val cardAlpha = maxOf(theme.settingsAlpha, 232).coerceIn(0, 255)
        BlurHelper.applyGlassSurface(
            view = binding.noteEditorCard,
            theme = theme,
            cornerRadiusDp = 0f,
            alpha = cardAlpha,
            borderWidthDp = 0f,
            shadowElevationDp = 0f
        )
        binding.tvNoteEditorTitle.setTextColor(theme.textColor)
        binding.tvNoteEditorTitle.typeface = theme.typeface ?: Typeface.DEFAULT_BOLD
        binding.tvNoteEditorStats.setTextColor(theme.textSecondaryColor)
        binding.btnNoteEditorCancel.imageTintList = ColorStateList.valueOf(theme.textColor)

        binding.etNoteMarkdown.setTextColor(theme.textColor)
        binding.etNoteMarkdown.setHintTextColor(theme.textSecondaryColor)
        binding.etNoteMarkdown.typeface = theme.typeface ?: Typeface.DEFAULT

        binding.tvNotePreview.setTextColor(theme.textColor)
        binding.tvNotePreview.typeface = theme.typeface ?: Typeface.DEFAULT

        val outlineTint = ColorStateList.valueOf(theme.outlineColor)
        listOf(
            binding.btnMdHeading,
            binding.btnMdBold,
            binding.btnMdItalic,
            binding.btnMdList,
            binding.btnMdQuote,
            binding.btnMdCode
        ).forEach { btn ->
            btn.setTextColor(theme.textColor)
            btn.strokeColor = outlineTint
        }
        binding.btnNoteEditorSave.backgroundTintList = ColorStateList.valueOf(theme.accentColor)
        binding.btnNoteEditorSave.setTextColor(theme.onAccentColor)
    }

    private fun hideKeyboard() {
        val imm = binding.root.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(binding.etNoteMarkdown.windowToken, 0)
    }
}
