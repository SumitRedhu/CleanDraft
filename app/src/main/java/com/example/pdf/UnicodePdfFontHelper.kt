package com.example.pdf

import android.annotation.SuppressLint
import android.content.Context
import androidx.annotation.FontRes
import com.example.R
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font

internal object UnicodePdfFontHelper {

    @SuppressLint("ResourceType")
    fun loadFontOrFallback(
        context: Context,
        document: PDDocument,
        @FontRes fontResId: Int,
        fallback: PDFont = PDType1Font.HELVETICA
    ): PDFont {
        return runCatching {
            context.resources.openRawResource(fontResId).use { stream ->
                PDType0Font.load(document, stream, true)
            }
        }.getOrDefault(fallback)
    }

    fun loadUiSans(context: Context, document: PDDocument): PDFont =
        loadFontOrFallback(context, document, R.font.plus_jakarta_sans, PDType1Font.HELVETICA)

    fun loadSerif(context: Context, document: PDDocument): PDFont =
        loadFontOrFallback(context, document, R.font.fraunces, PDType1Font.TIMES_ROMAN)

    fun loadMono(context: Context, document: PDDocument): PDFont =
        loadFontOrFallback(context, document, R.font.jetbrains_mono, PDType1Font.COURIER)

    /**
     * Filters any characters unsupported by the selected PDFont (Type0 or Type1) so PDFBox
     * never throws IllegalArgumentException while preserving Unicode glyphs supported by embedded TTFs.
     */
    fun safePdfText(font: PDFont, raw: String): String {
        if (raw.isEmpty()) return ""
        val normalized = raw
            .replace("\t", "    ")
            .replace('\u00A0', ' ')

        if (font is PDType1Font) {
            return normalizeType1WinAnsiText(normalized)
        }

        val sb = StringBuilder(normalized.length)
        var i = 0
        while (i < normalized.length) {
            val cp = normalized.codePointAt(i)
            val charCount = Character.charCount(cp)
            val chStr = normalized.substring(i, i + charCount)
            if (cp < 32) {
                sb.append(' ')
            } else {
                val encodable = runCatching {
                    font.encode(chStr)
                    true
                }.getOrDefault(false)
                if (encodable) {
                    sb.append(chStr)
                } else {
                    when (chStr) {
                        "\u2018", "\u2019" -> sb.append('\'')
                        "\u201C", "\u201D" -> sb.append('"')
                        "\u2013", "\u2014" -> sb.append('-')
                        "\u2022" -> sb.append('*')
                        "\u2026" -> sb.append("...")
                        else -> sb.append(' ')
                    }
                }
            }
            i += charCount
        }
        return sb.toString()
    }

    internal fun normalizeType1WinAnsiText(raw: String): String {
        if (raw.isEmpty()) return ""
        val normalized = raw
            .replace("\t", "    ")
            .replace('\u00A0', ' ')
        return buildString(normalized.length) {
            normalized.forEach { ch ->
                when (ch) {
                    '\u2018', '\u2019' -> append('\'')
                    '\u201C', '\u201D' -> append('"')
                    '\u2013', '\u2014' -> append('-')
                    '\u2022' -> append('*')
                    '\u2026' -> append("...")
                    else -> if (ch.code in 32..126 || ch.code in 160..255) append(ch) else append(' ')
                }
            }
        }
    }
}
