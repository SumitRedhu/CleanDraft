package com.example.pdf

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.data.local.DocumentEntity
import com.example.data.local.DocumentStatus
import com.example.data.local.WorkspacePathGuard
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

enum class MarkdownPaperSize(val label: String, val rect: PDRectangle) {
    A4("A4", PDRectangle.A4),
    LETTER("Letter", PDRectangle.LETTER)
}

enum class MarkdownFontStyle(val label: String) {
    SANS("Modern Sans"),
    SERIF("Classic Serif"),
    MONO("Tech Mono")
}

data class MarkdownPdfOptions(
    val paperSize: MarkdownPaperSize = MarkdownPaperSize.A4,
    val fontStyle: MarkdownFontStyle = MarkdownFontStyle.SANS,
    val includePageNumbers: Boolean = true
)

data class ImportedTextDocument(
    val title: String,
    val content: String
)

private sealed class MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock()
    data object HorizontalRule : MdBlock()
    data class CodeBlock(val lines: List<String>) : MdBlock()
    data class Quote(val text: String) : MdBlock()
    data class ListItem(val marker: String, val text: String) : MdBlock()
    data class Paragraph(val text: String) : MdBlock()
    data object BlankSpace : MdBlock()
}

private enum class SpanStyle { NORMAL, BOLD, ITALIC, CODE }

private data class StyledSpan(val text: String, val style: SpanStyle)

class MarkdownPdfEngine(private val context: Context) {

    private val workspaceDir: File by lazy {
        File(context.filesDir, "workspace").apply { if (!exists()) mkdirs() }
    }

    @Volatile
    private var initialized = false

    private fun ensureInit() {
        if (!initialized) {
            synchronized(this) {
                if (!initialized) {
                    PDFBoxResourceLoader.init(context.applicationContext)
                    initialized = true
                }
            }
        }
    }

    suspend fun readTextFromUri(uri: Uri): ImportedTextDocument = withContext(Dispatchers.IO) {
        if (!WorkspacePathGuard.isSafeIncomingUri(uri, context)) {
            throw SecurityException("Blocked unsafe file URI.")
        }
        val rawName = resolveDisplayName(uri) ?: "Imported_Note.md"
        val cleanTitle = WorkspacePathGuard.sanitizeDisplayTitle(
            rawName.substringBeforeLast('.'),
            fallback = "Imported_Note"
        )
        val text = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
            val buf = StringBuilder()
            var total = 0
            val maxChars = 250_000
            val chunk = CharArray(4096)
            var read = reader.read(chunk)
            while (read > 0 && total < maxChars) {
                val take = minOf(read, maxChars - total)
                buf.append(chunk, 0, take)
                total += take
                read = reader.read(chunk)
            }
            buf.toString()
        } ?: throw IllegalStateException("Unable to read selected text or Markdown file.")

        if (text.isBlank()) {
            throw IllegalStateException("Selected file is empty.")
        }
        ImportedTextDocument(title = cleanTitle, content = text)
    }

    suspend fun createPdfFromMarkdown(
        markdownText: String,
        outputTitle: String,
        options: MarkdownPdfOptions
    ): DocumentEntity = withContext(Dispatchers.IO) {
        ensureInit()
        require(markdownText.isNotBlank()) { "Enter or import Markdown or text first." }
        val cleanTitle = WorkspacePathGuard.sanitizeDisplayTitle(outputTitle, fallback = "CleanDraft_Document")
        val destFile = createUniqueWorkspaceFile(cleanTitle)

        val blocks = parseMarkdownBlocks(markdownText)
        val pageRect = options.paperSize.rect
        val marginX = 54f
        val topMargin = 56f
        val bottomMargin = 56f
        val contentWidth = pageRect.width - (marginX * 2f)

        try {
            PDDocument().use { doc ->
            val regularFont = when (options.fontStyle) {
                MarkdownFontStyle.SANS -> UnicodePdfFontHelper.loadUiSans(context, doc)
                MarkdownFontStyle.SERIF -> UnicodePdfFontHelper.loadSerif(context, doc)
                MarkdownFontStyle.MONO -> UnicodePdfFontHelper.loadMono(context, doc)
            }
            val codeFont = UnicodePdfFontHelper.loadMono(context, doc)

            var page = PDPage(pageRect).also { doc.addPage(it) }
            var cs = PDPageContentStream(doc, page)
            var cursorY = pageRect.height - topMargin

            fun startNewPage() {
                cs.close()
                page = PDPage(pageRect).also { doc.addPage(it) }
                cs = PDPageContentStream(doc, page)
                cursorY = pageRect.height - topMargin
            }

            fun ensureSpace(neededHeight: Float) {
                if (cursorY - neededHeight < bottomMargin) {
                    startNewPage()
                }
            }

            fun fontFor(style: SpanStyle): PDFont =
                if (style == SpanStyle.CODE) codeFont else regularFont

            fun drawStyledParagraph(
                text: String,
                fontSize: Float,
                lineHeight: Float,
                startX: Float,
                maxLineWidth: Float,
                forceBold: Boolean = false,
                rgb: Triple<Int, Int, Int> = Triple(28, 32, 38),
                leftBarRgb: Triple<Int, Int, Int>? = null
            ) {
                val spans = tokenizeInlineMarkdown(text)
                val lines = wrapStyledSpans(spans, maxLineWidth, fontSize, forceBold) { style ->
                    fontFor(style)
                }
                lines.forEach { lineSpans ->
                    ensureSpace(lineHeight)
                    if (leftBarRgb != null) {
                        cs.setNonStrokingColor(leftBarRgb.first, leftBarRgb.second, leftBarRgb.third)
                        cs.addRect(startX - 10f, cursorY - 3f, 2.5f, lineHeight - 1f)
                        cs.fill()
                    }
                    var x = startX
                    lineSpans.forEach { span ->
                        val f = fontFor(span.style)
                        val spanFontSize = if (span.style == SpanStyle.CODE && !forceBold) {
                            (fontSize - 0.8f).coerceAtLeast(8f)
                        } else {
                            fontSize
                        }
                        val safeText = UnicodePdfFontHelper.safePdfText(f, span.text)
                        val w = measureTextSafe(f, safeText, spanFontSize)
                        if (span.style == SpanStyle.CODE) {
                            cs.setNonStrokingColor(238, 241, 246)
                            cs.addRect(x - 1.5f, cursorY - 2.5f, w + 3f, spanFontSize + 3.5f)
                            cs.fill()
                        }
                        val drawBold = forceBold || span.style == SpanStyle.BOLD
                        cs.beginText()
                        cs.setFont(f, spanFontSize)
                        cs.setNonStrokingColor(rgb.first, rgb.second, rgb.third)
                        if (drawBold) {
                            cs.setStrokingColor(rgb.first, rgb.second, rgb.third)
                            cs.setLineWidth((spanFontSize * 0.028f).coerceIn(0.25f, 0.75f))
                            cs.setRenderingMode(RenderingMode.FILL_STROKE)
                        } else {
                            cs.setRenderingMode(RenderingMode.FILL)
                        }
                        cs.newLineAtOffset(x, cursorY)
                        cs.showText(safeText)
                        cs.endText()
                        if (drawBold) {
                            cs.setRenderingMode(RenderingMode.FILL)
                        }
                        x += w
                    }
                    cursorY -= lineHeight
                }
            }

            try {
                blocks.forEach { block ->
                    when (block) {
                        MdBlock.BlankSpace -> {
                            cursorY -= 7f
                        }
                        MdBlock.HorizontalRule -> {
                            ensureSpace(16f)
                            cursorY -= 5f
                            cs.setStrokingColor(203, 213, 225)
                            cs.setLineWidth(0.9f)
                            cs.moveTo(marginX, cursorY)
                            cs.lineTo(pageRect.width - marginX, cursorY)
                            cs.stroke()
                            cursorY -= 11f
                        }
                        is MdBlock.Heading -> {
                            val (size, lead, spaceBefore, spaceAfter) = when (block.level) {
                                1 -> listOf(20f, 25f, 6f, 8f)
                                2 -> listOf(15f, 20f, 8f, 5f)
                                else -> listOf(12.5f, 17f, 6f, 4f)
                            }
                            if (cursorY < pageRect.height - topMargin - 4f) {
                                cursorY -= spaceBefore
                            }
                            ensureSpace(lead + 8f)
                            drawStyledParagraph(
                                text = block.text,
                                fontSize = size,
                                lineHeight = lead,
                                startX = marginX,
                                maxLineWidth = contentWidth,
                                forceBold = true,
                                rgb = Triple(19, 34, 56)
                            )
                            if (block.level == 1) {
                                cs.setStrokingColor(203, 213, 225)
                                cs.setLineWidth(0.8f)
                                cs.moveTo(marginX, cursorY + 4f)
                                cs.lineTo(pageRect.width - marginX, cursorY + 4f)
                                cs.stroke()
                            }
                            cursorY -= spaceAfter
                        }
                        is MdBlock.Paragraph -> {
                            drawStyledParagraph(
                                text = block.text,
                                fontSize = 11f,
                                lineHeight = 16f,
                                startX = marginX,
                                maxLineWidth = contentWidth
                            )
                            cursorY -= 5f
                        }
                        is MdBlock.Quote -> {
                            drawStyledParagraph(
                                text = block.text,
                                fontSize = 10.5f,
                                lineHeight = 15.5f,
                                startX = marginX + 16f,
                                maxLineWidth = contentWidth - 16f,
                                rgb = Triple(75, 85, 99),
                                leftBarRgb = Triple(52, 102, 165)
                            )
                            cursorY -= 4f
                        }
                        is MdBlock.ListItem -> {
                            val indent = 18f
                            val markerText = UnicodePdfFontHelper.safePdfText(regularFont, block.marker)
                            ensureSpace(16f)
                            cs.beginText()
                            cs.setFont(regularFont, 10.5f)
                            cs.setNonStrokingColor(34, 62, 98)
                            cs.newLineAtOffset(marginX + 4f, cursorY)
                            cs.showText(markerText)
                            cs.endText()

                            drawStyledParagraph(
                                text = block.text,
                                fontSize = 11f,
                                lineHeight = 16f,
                                startX = marginX + indent,
                                maxLineWidth = contentWidth - indent
                            )
                            cursorY -= 3f
                        }
                        is MdBlock.CodeBlock -> {
                            val codeSize = 9.2f
                            val codeLead = 13.5f
                            val maxCodeLineWidth = contentWidth - 16f
                            val wrappedCodeLines = block.lines.flatMap { raw ->
                                wrapMonospaceLine(UnicodePdfFontHelper.safePdfText(codeFont, raw), codeFont, codeSize, maxCodeLineWidth)
                            }
                            cursorY -= 3f
                            wrappedCodeLines.forEach { codeLine ->
                                ensureSpace(codeLead + 4f)
                                cs.setNonStrokingColor(243, 245, 248)
                                cs.addRect(marginX, cursorY - 3.5f, contentWidth, codeLead)
                                cs.fill()

                                cs.beginText()
                                cs.setFont(codeFont, codeSize)
                                cs.setNonStrokingColor(30, 41, 59)
                                cs.newLineAtOffset(marginX + 8f, cursorY)
                                cs.showText(codeLine)
                                cs.endText()
                                cursorY -= codeLead
                            }
                            cursorY -= 7f
                        }
                    }
                }
            } finally {
                cs.close()
            }

            if (options.includePageNumbers) {
                val totalPages = doc.numberOfPages
                for (i in 0 until totalPages) {
                    val p = doc.getPage(i)
                    val label = "Page ${i + 1} of $totalPages"
                    val labelW = measureTextSafe(regularFont, label, 9f)
                    PDPageContentStream(
                        doc,
                        p,
                        PDPageContentStream.AppendMode.APPEND,
                        true,
                        true
                    ).use { footerCs ->
                        footerCs.beginText()
                        footerCs.setFont(regularFont, 9f)
                        footerCs.setNonStrokingColor(110, 118, 129)
                        footerCs.newLineAtOffset((pageRect.width - labelW) / 2f, 26f)
                        footerCs.showText(label)
                        footerCs.endText()
                    }
                }
            }

                // Born privacy-clean: clear all identifying document info & XMP metadata
                doc.documentInformation.apply {
                    title = null
                    author = null
                    creator = null
                    producer = null
                    subject = null
                    keywords = null
                    creationDate = null
                    modificationDate = null
                }
                doc.documentCatalog.metadata = null
                doc.save(destFile)
            }

            val searchablePlain = markdownText
                .replace(Regex("[#*`>_~]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(8000)

            var pageCount = 1
            runCatching { PDDocument.load(destFile).use { pageCount = it.numberOfPages } }

            DocumentEntity(
                title = cleanTitle,
                filePath = destFile.absolutePath,
                fileSizeBytes = destFile.length(),
                pageCount = pageCount,
                sha256 = computeSha256(destFile),
                status = DocumentStatus.TYPESET.name,
                isEncrypted = false,
                isSigned = false,
                hasOcrText = false,
                extractedText = searchablePlain
            )
        } catch (t: Throwable) {
            runCatching { destFile.delete() }
            throw t
        }
    }

    private fun parseMarkdownBlocks(raw: String): List<MdBlock> {
        val lines = raw.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = mutableListOf<MdBlock>()
        var inCode = false
        val codeLines = mutableListOf<String>()
        val paraBuffer = mutableListOf<String>()

        fun flushParagraph() {
            if (paraBuffer.isNotEmpty()) {
                out.add(MdBlock.Paragraph(paraBuffer.joinToString(" ")))
                paraBuffer.clear()
            }
        }

        lines.forEach { rawLine ->
            val trimmed = rawLine.trim()
            if (trimmed.startsWith("```")) {
                flushParagraph()
                if (inCode) {
                    out.add(MdBlock.CodeBlock(codeLines.toList()))
                    codeLines.clear()
                    inCode = false
                } else {
                    inCode = true
                }
                return@forEach
            }

            if (inCode) {
                codeLines.add(rawLine)
                return@forEach
            }

            if (trimmed.isEmpty()) {
                flushParagraph()
                if (out.lastOrNull() != MdBlock.BlankSpace) {
                    out.add(MdBlock.BlankSpace)
                }
                return@forEach
            }

            if (trimmed.matches(Regex("^([-*_])\\1{2,}$"))) {
                flushParagraph()
                out.add(MdBlock.HorizontalRule)
                return@forEach
            }

            val headingMatch = Regex("^(#{1,3})\\s+(.+)$").find(trimmed)
            if (headingMatch != null) {
                flushParagraph()
                val level = headingMatch.groupValues[1].length
                out.add(MdBlock.Heading(level, headingMatch.groupValues[2].trim()))
                return@forEach
            }

            if (trimmed.startsWith(">")) {
                flushParagraph()
                val quoteBody = trimmed.removePrefix(">").trim()
                if (quoteBody.isNotEmpty()) out.add(MdBlock.Quote(quoteBody))
                return@forEach
            }

            val bulletMatch = Regex("^[-*+]\\s+(.+)$").find(trimmed)
            if (bulletMatch != null) {
                flushParagraph()
                out.add(MdBlock.ListItem("-", bulletMatch.groupValues[1].trim()))
                return@forEach
            }

            val numMatch = Regex("^(\\d+\\.)\\s+(.+)$").find(trimmed)
            if (numMatch != null) {
                flushParagraph()
                out.add(MdBlock.ListItem(numMatch.groupValues[1], numMatch.groupValues[2].trim()))
                return@forEach
            }

            paraBuffer.add(trimmed)
        }

        flushParagraph()
        if (inCode && codeLines.isNotEmpty()) {
            out.add(MdBlock.CodeBlock(codeLines.toList()))
        }
        return out
    }

    private fun tokenizeInlineMarkdown(input: String): List<StyledSpan> {
        val result = mutableListOf<StyledSpan>()
        var i = 0
        val current = StringBuilder()

        fun flushNormal() {
            if (current.isNotEmpty()) {
                result.add(StyledSpan(current.toString(), SpanStyle.NORMAL))
                current.clear()
            }
        }

        while (i < input.length) {
            when {
                input.startsWith("**", i) -> {
                    val end = input.indexOf("**", i + 2)
                    if (end > i + 2) {
                        flushNormal()
                        result.add(StyledSpan(input.substring(i + 2, end), SpanStyle.BOLD))
                        i = end + 2
                    } else {
                        current.append("**")
                        i += 2
                    }
                }
                input[i] == '`' -> {
                    val end = input.indexOf('`', i + 1)
                    if (end > i + 1) {
                        flushNormal()
                        result.add(StyledSpan(input.substring(i + 1, end), SpanStyle.CODE))
                        i = end + 1
                    } else {
                        current.append('`')
                        i++
                    }
                }
                input[i] == '*' && (i + 1 >= input.length || input[i + 1] != '*') -> {
                    val end = input.indexOf('*', i + 1)
                    if (end > i + 1) {
                        flushNormal()
                        result.add(StyledSpan(input.substring(i + 1, end), SpanStyle.ITALIC))
                        i = end + 1
                    } else {
                        current.append('*')
                        i++
                    }
                }
                else -> {
                    current.append(input[i])
                    i++
                }
            }
        }
        flushNormal()
        return if (result.isEmpty()) listOf(StyledSpan("", SpanStyle.NORMAL)) else result
    }

    private fun wrapStyledSpans(
        spans: List<StyledSpan>,
        maxWidth: Float,
        fontSize: Float,
        forceBold: Boolean = false,
        fontLookup: (SpanStyle) -> PDFont
    ): List<List<StyledSpan>> {
        val tokens = mutableListOf<StyledSpan>()
        spans.forEach { span ->
            val pieces = Regex("(\\S+\\s*|\\s+)").findAll(span.text).map { it.value }.toList()
            pieces.forEach { piece ->
                if (piece.isNotEmpty()) tokens.add(StyledSpan(piece, span.style))
            }
        }
        if (tokens.isEmpty()) return emptyList()

        val lines = mutableListOf<List<StyledSpan>>()
        val currentLine = mutableListOf<StyledSpan>()
        var currentWidth = 0f

        tokens.forEach { token ->
            val f = fontLookup(token.style)
            val sSize = if (token.style == SpanStyle.CODE && !forceBold) {
                (fontSize - 0.8f).coerceAtLeast(8f)
            } else {
                fontSize
            }
            val tokW = measureTextSafe(f, token.text, sSize)
            if (currentWidth + tokW > maxWidth && currentLine.isNotEmpty()) {
                lines.add(mergeAdjacentSameStyle(currentLine))
                currentLine.clear()
                currentWidth = 0f
                val trimmedStart = token.text.trimStart()
                if (trimmedStart.isNotEmpty()) {
                    val trimmedW = measureTextSafe(f, trimmedStart, sSize)
                    if (trimmedW > maxWidth) {
                        val splitChunks = wrapMonospaceLine(trimmedStart, f, sSize, maxWidth)
                        splitChunks.dropLast(1).forEach { chunk ->
                            lines.add(listOf(token.copy(text = chunk)))
                        }
                        val tail = splitChunks.last()
                        currentLine.add(token.copy(text = tail))
                        currentWidth = measureTextSafe(f, tail, sSize)
                    } else {
                        val trimmedToken = token.copy(text = trimmedStart)
                        currentLine.add(trimmedToken)
                        currentWidth = trimmedW
                    }
                }
            } else if (tokW > maxWidth && currentLine.isEmpty()) {
                val splitChunks = wrapMonospaceLine(token.text, f, sSize, maxWidth)
                splitChunks.dropLast(1).forEach { chunk ->
                    lines.add(listOf(token.copy(text = chunk)))
                }
                val tail = splitChunks.last()
                currentLine.add(token.copy(text = tail))
                currentWidth = measureTextSafe(f, tail, sSize)
            } else {
                currentLine.add(token)
                currentWidth += tokW
            }
        }
        if (currentLine.isNotEmpty()) {
            lines.add(mergeAdjacentSameStyle(currentLine))
        }
        return lines
    }

    private fun mergeAdjacentSameStyle(list: List<StyledSpan>): List<StyledSpan> {
        if (list.isEmpty()) return emptyList()
        val merged = mutableListOf<StyledSpan>()
        var prev = list.first()
        for (i in 1 until list.size) {
            val next = list[i]
            if (next.style == prev.style) {
                prev = prev.copy(text = prev.text + next.text)
            } else {
                merged.add(prev)
                prev = next
            }
        }
        merged.add(prev)
        return merged
    }

    private fun wrapMonospaceLine(
        line: String,
        font: PDFont,
        fontSize: Float,
        maxWidth: Float
    ): List<String> {
        if (line.isEmpty()) return listOf(" ")
        val out = mutableListOf<String>()
        var start = 0
        while (start < line.length) {
            var end = line.length
            while (end > start + 1 && measureTextSafe(font, line.substring(start, end), fontSize) > maxWidth) {
                end--
            }
            out.add(line.substring(start, end))
            start = end
        }
        return out
    }

    private fun measureTextSafe(font: PDFont, text: String, fontSize: Float): Float {
        val safe = UnicodePdfFontHelper.safePdfText(font, text)
        return runCatching { font.getStringWidth(safe) / 1000f * fontSize }
            .getOrDefault(safe.length * fontSize * 0.52f)
    }

    private fun resolveDisplayName(uri: Uri): String? {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return cursor.getString(idx)
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun createUniqueWorkspaceFile(baseTitle: String): File {
        val safeName = WorkspacePathGuard.sanitizeFileName(baseTitle, fallback = "CleanDraft_Document")
        return File(workspaceDir, "${safeName}_${WorkspacePathGuard.nextUniqueSuffix()}.pdf")
    }

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            var read = input.read(buf)
            while (read > 0) {
                digest.update(buf, 0, read)
                read = input.read(buf)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
