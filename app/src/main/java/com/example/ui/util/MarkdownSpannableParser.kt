package com.example.ui.util

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import androidx.core.graphics.ColorUtils

/**
 * Parser Markdown propio y ligero sobre SpannableStringBuilder (sin WebView ni librerías externas).
 * Soporta en tiempo lineal O(n):
 * - Títulos con `# `, `## `, `### `
 * - Negrita con `**texto**`
 * - Cursiva con `*texto*`
 * - Listas con `- elemento`
 * - Citas con `> texto`
 * - Código en línea con `` `código` `` y bloques con ```
 */
object MarkdownSpannableParser {

    const val MAX_INPUT_CHARS = 32_768

    private class FrostQuoteSpan(
        private val stripeColor: Int,
        private val stripeWidthPx: Float,
        private val gapWidthPx: Float
    ) : LeadingMarginSpan {
        override fun getLeadingMargin(first: Boolean): Int =
            (stripeWidthPx + gapWidthPx).toInt()

        override fun drawLeadingMargin(
            c: Canvas,
            p: Paint,
            x: Int,
            dir: Int,
            top: Int,
            baseline: Int,
            bottom: Int,
            text: CharSequence?,
            start: Int,
            end: Int,
            first: Boolean,
            layout: Layout?
        ) {
            val prevStyle = p.style
            val prevColor = p.color
            p.style = Paint.Style.FILL
            p.color = stripeColor
            val left = if (dir > 0) x.toFloat() else x.toFloat() - stripeWidthPx
            val right = left + stripeWidthPx
            c.drawRect(left, top.toFloat(), right, bottom.toFloat(), p)
            p.style = prevStyle
            p.color = prevColor
        }
    }

    fun parse(
        markdown: String,
        textColor: Int,
        secondaryTextColor: Int,
        accentColor: Int,
        density: Float = 2f
    ): Spanned {
        if (markdown.isEmpty()) return SpannableStringBuilder("")
        val bounded = if (markdown.length > MAX_INPUT_CHARS) {
            markdown.substring(0, MAX_INPUT_CHARS)
        } else {
            markdown
        }
        val normalized = bounded.replace("\r\n", "\n").replace('\r', '\n')
        val out = SpannableStringBuilder()
        val lines = normalized.split('\n')
        val codeBg = ColorUtils.setAlphaComponent(accentColor, 36)
        val quoteStripeColor = ColorUtils.setAlphaComponent(accentColor, 200)
        val listIndent = (12f * density).toInt().coerceAtLeast(10)
        val stripeWidth = (3f * density).coerceAtLeast(3f)
        val quoteGap = (10f * density).coerceAtLeast(10f)

        var inCodeBlock = false
        for (idx in lines.indices) {
            val line = lines[idx]
            val trimmedStart = line.trimStart()
            if (trimmedStart.startsWith("```")) {
                inCodeBlock = !inCodeBlock
                continue
            }
            if (out.isNotEmpty()) {
                out.append('\n')
            }
            val lineStart = out.length

            if (inCodeBlock) {
                out.append(line)
                val lineEnd = out.length
                if (lineEnd > lineStart) {
                    out.setSpan(TypefaceSpan("monospace"), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(BackgroundColorSpan(codeBg), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(RelativeSizeSpan(0.90f), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                continue
            }

            when {
                trimmedStart.startsWith("### ") -> {
                    appendInlineMarkdown(out, trimmedStart.substring(4), codeBg, accentColor)
                    val lineEnd = out.length
                    if (lineEnd > lineStart) {
                        out.setSpan(StyleSpan(Typeface.BOLD), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        out.setSpan(RelativeSizeSpan(1.08f), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                trimmedStart.startsWith("## ") -> {
                    appendInlineMarkdown(out, trimmedStart.substring(3), codeBg, accentColor)
                    val lineEnd = out.length
                    if (lineEnd > lineStart) {
                        out.setSpan(StyleSpan(Typeface.BOLD), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        out.setSpan(RelativeSizeSpan(1.16f), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                trimmedStart.startsWith("# ") -> {
                    appendInlineMarkdown(out, trimmedStart.substring(2), codeBg, accentColor)
                    val lineEnd = out.length
                    if (lineEnd > lineStart) {
                        out.setSpan(StyleSpan(Typeface.BOLD), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        out.setSpan(RelativeSizeSpan(1.26f), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                trimmedStart.startsWith("> ") || trimmedStart == ">" -> {
                    val content = if (trimmedStart.length > 2) trimmedStart.substring(2) else ""
                    appendInlineMarkdown(out, content, codeBg, accentColor)
                    val lineEnd = out.length
                    if (lineEnd > lineStart) {
                        out.setSpan(
                            FrostQuoteSpan(quoteStripeColor, stripeWidth, quoteGap),
                            lineStart,
                            lineEnd,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                        out.setSpan(ForegroundColorSpan(secondaryTextColor), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        out.setSpan(StyleSpan(Typeface.ITALIC), lineStart, lineEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                trimmedStart.startsWith("- ") || trimmedStart.startsWith("* ") -> {
                    out.append("• ")
                    appendInlineMarkdown(out, trimmedStart.substring(2), codeBg, accentColor)
                    val lineEnd = out.length
                    if (lineEnd > lineStart) {
                        out.setSpan(
                            LeadingMarginSpan.Standard(0, listIndent),
                            lineStart,
                            lineEnd,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                    }
                }
                else -> {
                    appendInlineMarkdown(out, line, codeBg, accentColor)
                }
            }
        }

        // Asegurar color base explícito si el primer span no fija color general
        if (out.isNotEmpty()) {
            out.setSpan(ForegroundColorSpan(textColor), 0, 0, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        }
        return out
    }

    private fun appendInlineMarkdown(
        out: SpannableStringBuilder,
        text: String,
        codeBgColor: Int,
        accentColor: Int
    ) {
        val len = text.length
        var i = 0
        while (i < len) {
            val c = text[i]
            // Escaped character
            if (c == '\\' && i + 1 < len) {
                out.append(text[i + 1])
                i += 2
                continue
            }
            // Inline code: `...`
            if (c == '`') {
                val close = text.indexOf('`', i + 1)
                if (close > i + 1) {
                    val spanStart = out.length
                    out.append(text, i + 1, close)
                    val spanEnd = out.length
                    out.setSpan(TypefaceSpan("monospace"), spanStart, spanEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(BackgroundColorSpan(codeBgColor), spanStart, spanEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(ForegroundColorSpan(accentColor), spanStart, spanEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(RelativeSizeSpan(0.92f), spanStart, spanEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    i = close + 1
                    continue
                }
            }
            // Bold: **...**
            if (c == '*' && i + 1 < len && text[i + 1] == '*') {
                val close = text.indexOf("**", i + 2)
                if (close > i + 2) {
                    val spanStart = out.length
                    appendInlineMarkdown(out, text.substring(i + 2, close), codeBgColor, accentColor)
                    val spanEnd = out.length
                    if (spanEnd > spanStart) {
                        out.setSpan(StyleSpan(Typeface.BOLD), spanStart, spanEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    i = close + 2
                    continue
                }
            }
            // Italic: *...*
            if (c == '*') {
                val close = findSingleClosingAsterisk(text, i + 1)
                if (close > i + 1) {
                    val spanStart = out.length
                    appendInlineMarkdown(out, text.substring(i + 1, close), codeBgColor, accentColor)
                    val spanEnd = out.length
                    if (spanEnd > spanStart) {
                        out.setSpan(StyleSpan(Typeface.ITALIC), spanStart, spanEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    i = close + 1
                    continue
                }
            }
            out.append(c)
            i++
        }
    }

    private fun findSingleClosingAsterisk(text: String, start: Int): Int {
        var idx = start
        while (idx < text.length) {
            if (text[idx] == '\\') {
                idx += 2
                continue
            }
            if (text[idx] == '`') {
                val closeCode = text.indexOf('`', idx + 1)
                if (closeCode > idx) {
                    idx = closeCode + 1
                    continue
                }
            }
            if (text[idx] == '*') {
                val isDouble = idx + 1 < text.length && text[idx + 1] == '*'
                val prevDouble = idx > start && text[idx - 1] == '*'
                if (!isDouble && !prevDouble) {
                    return idx
                }
                idx += 2
                continue
            }
            idx++
        }
        return -1
    }
}
