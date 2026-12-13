package com.example.data.pdf

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import androidx.core.content.res.ResourcesCompat
import com.example.R
import com.example.data.model.StructuredStudyNotes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class StudyNotesPdfExporter(private val context: Context) {
    companion object {
        private const val PAGE_WIDTH = 595
        private const val PAGE_HEIGHT = 842
        private const val MARGIN_H = 48f
        private const val MARGIN_TOP = 64f
        private const val MARGIN_BOTTOM = 56f
        private const val CONTENT_WIDTH = (PAGE_WIDTH - MARGIN_H * 2).toInt()
    }

    private val bgCream = Color.parseColor("#FAF9F5")
    private val cardBeige = Color.parseColor("#F2EFE9")
    private val tableHeaderBg = Color.parseColor("#E8E3D9")
    private val inkCharcoal = Color.parseColor("#1F1E1C")
    private val mutedSlate = Color.parseColor("#6B665E")
    private val terracotta = Color.parseColor("#C15F3C")
    private val hairline = Color.parseColor("#DFDBD0")

    private val serifTypeface: Typeface by lazy {
        ResourcesCompat.getFont(context, R.font.newsreader) ?: Typeface.SERIF
    }

    private val sansTypeface: Typeface by lazy {
        ResourcesCompat.getFont(context, R.font.plus_jakarta_sans) ?: Typeface.SANS_SERIF
    }

    suspend fun exportToPdf(
        notes: StructuredStudyNotes,
        sourceNames: List<String>,
        outputFile: File
    ): File = withContext(Dispatchers.IO) {
        outputFile.parentFile?.mkdirs()

        val document = PdfDocument()
        try {
            // 1. Cover Page
            drawCoverPage(document, notes, sourceNames)

            // 2. Content Pages
            val writer = ContentPaginator(document, notes.title)
            writer.ensureStarted()

            if (notes.overview.isNotBlank()) {
                writer.drawSectionHeading("Overview")
                writer.drawParagraph(notes.overview)
                writer.advance(10f)
            }

            if (notes.keyTakeaways.isNotEmpty()) {
                writer.drawCalloutBox(
                    label = "Key Highlights",
                    body = notes.keyTakeaways.joinToString("\n") { "• $it" }
                )
                writer.advance(12f)
            }

            for (section in notes.sections) {
                writer.drawSectionHeading(section.heading)
                if (section.summary.isNotBlank()) {
                    writer.drawParagraph(section.summary)
                }
                for (bullet in section.bulletPoints) {
                    writer.drawBullet(bullet)
                }
                if (section.highlightCallout.isNotBlank()) {
                    writer.advance(4f)
                    writer.drawCalloutBox("Important Note", section.highlightCallout)
                }
                writer.advance(10f)
            }

            if (notes.definitions.isNotEmpty()) {
                writer.drawSectionHeading("Key Definitions")
                for (def in notes.definitions) {
                    writer.drawDefinitionRow(def.term, def.definition)
                }
                writer.advance(10f)
            }

            for (table in notes.tables) {
                if (table.headers.isNotEmpty()) {
                    writer.drawSectionHeading(table.caption.ifBlank { "Comparison Table" })
                    writer.drawTable(table.headers, table.rows)
                    writer.advance(12f)
                }
            }

            if (notes.citations.isNotEmpty()) {
                writer.drawSectionHeading("Referenced PDF Sources")
                notes.citations.distinctBy { "${it.fileName}#${it.pageNumber}" }.forEach { cite ->
                    writer.drawBullet("${cite.fileName} — Page ${cite.pageNumber}: \"${cite.quotedPassage.take(180)}\"")
                }
            }

            writer.finish()

            FileOutputStream(outputFile).use { out ->
                document.writeTo(out)
            }
            outputFile
        } finally {
            document.close()
        }
    }

    private fun drawCoverPage(
        document: PdfDocument,
        notes: StructuredStudyNotes,
        sourceNames: List<String>
    ) {
        val pageInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, 1).create()
        val page = document.startPage(pageInfo)
        val canvas = page.canvas

        canvas.drawColor(bgCream)

        val accentPaint = Paint().apply { color = terracotta }
        canvas.drawRect(MARGIN_H, 84f, MARGIN_H + 56f, 89f, accentPaint)

        val brandPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = terracotta
            textSize = 12f
            typeface = Typeface.create(sansTypeface, Typeface.BOLD)
            letterSpacing = 0.08f
        }
        canvas.drawText("JOHNGPT · STUDY NOTES", MARGIN_H, 114f, brandPaint)

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = inkCharcoal
            textSize = 30f
            typeface = Typeface.create(serifTypeface, Typeface.BOLD)
        }
        val titleLayout = buildStaticLayout(notes.title.ifBlank { "Study Notes" }, titlePaint, CONTENT_WIDTH)
        canvas.save()
        canvas.translate(MARGIN_H, 146f)
        titleLayout.draw(canvas)
        canvas.restore()

        var y = 146f + titleLayout.height + 16f

        if (notes.subtitle.isNotBlank()) {
            val subtitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = mutedSlate
                textSize = 15f
                typeface = sansTypeface
            }
            val subLayout = buildStaticLayout(notes.subtitle, subtitlePaint, CONTENT_WIDTH)
            canvas.save()
            canvas.translate(MARGIN_H, y)
            subLayout.draw(canvas)
            canvas.restore()
            y += subLayout.height + 24f
        }

        val linePaint = Paint().apply {
            color = hairline
            strokeWidth = 1f
        }
        canvas.drawLine(MARGIN_H, y, PAGE_WIDTH - MARGIN_H, y, linePaint)
        y += 24f

        val cardBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cardBeige }
        val sourcesText = if (sourceNames.isEmpty()) {
            "Uploaded Course PDFs"
        } else {
            sourceNames.joinToString("\n") { "• $it" }
        }
        val metaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = inkCharcoal
            textSize = 11.5f
            typeface = sansTypeface
        }
        val sourcesLayout = buildStaticLayout(sourcesText, metaPaint, CONTENT_WIDTH - 32)
        val boxHeight = sourcesLayout.height + 64f
        canvas.drawRoundRect(
            RectF(MARGIN_H, y, PAGE_WIDTH - MARGIN_H, y + boxHeight),
            12f,
            12f,
            cardBgPaint
        )

        val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = mutedSlate
            textSize = 10f
            typeface = Typeface.create(sansTypeface, Typeface.BOLD)
        }
        canvas.drawText("GROUNDED KNOWLEDGE SOURCES", MARGIN_H + 16f, y + 24f, labelPaint)
        canvas.save()
        canvas.translate(MARGIN_H + 16f, y + 38f)
        sourcesLayout.draw(canvas)
        canvas.restore()

        val dateStr = SimpleDateFormat("MMMM d, yyyy", Locale.getDefault()).format(Date())
        val footerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = mutedSlate
            textSize = 10.5f
            typeface = sansTypeface
        }
        canvas.drawText("Generated on $dateStr · Grounded strictly in uploaded PDFs", MARGIN_H, PAGE_HEIGHT - 44f, footerPaint)

        document.finishPage(page)
    }

    private fun buildStaticLayout(
        text: String,
        paint: TextPaint,
        width: Int
    ): StaticLayout {
        val isRtl = BilingualTextNormalizer.containsArabic(text)
        val alignment = if (isRtl) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(40))
            .setAlignment(alignment)
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
            .setLineSpacing(4f, 1.18f)
            .setIncludePad(false)
            .build()
    }

    private inner class ContentPaginator(
        private val document: PdfDocument,
        private val docTitle: String
    ) {
        private var currentPage: PdfDocument.Page? = null
        private var pageNumber = 1
        private var cursorY = MARGIN_TOP

        private val h1Paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = inkCharcoal
            textSize = 17f
            typeface = Typeface.create(serifTypeface, Typeface.BOLD)
        }
        private val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = inkCharcoal
            textSize = 11.2f
            typeface = sansTypeface
        }
        private val boldBodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = inkCharcoal
            textSize = 11.2f
            typeface = Typeface.create(sansTypeface, Typeface.BOLD)
        }
        private val calloutLabelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = terracotta
            textSize = 10.5f
            typeface = Typeface.create(sansTypeface, Typeface.BOLD)
        }

        fun ensureStarted() {
            if (currentPage == null) {
                startNewPage()
            }
        }

        private fun startNewPage() {
            currentPage?.let {
                drawChrome(it.canvas, pageNumber)
                document.finishPage(it)
            }
            pageNumber++
            val info = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create()
            currentPage = document.startPage(info).also { page ->
                page.canvas.drawColor(bgCream)
            }
            cursorY = MARGIN_TOP
        }

        private fun ensureSpace(neededHeight: Float) {
            ensureStarted()
            if (cursorY + neededHeight > PAGE_HEIGHT - MARGIN_BOTTOM) {
                startNewPage()
            }
        }

        fun advance(delta: Float) {
            cursorY += delta
        }

        fun drawSectionHeading(heading: String) {
            val layout = buildStaticLayout(heading, h1Paint, CONTENT_WIDTH)
            ensureSpace(layout.height + 22f)
            val canvas = currentPage!!.canvas
            canvas.save()
            canvas.translate(MARGIN_H, cursorY)
            layout.draw(canvas)
            canvas.restore()
            cursorY += layout.height + 6f
            val linePaint = Paint().apply {
                color = hairline
                strokeWidth = 1f
            }
            canvas.drawLine(MARGIN_H, cursorY, PAGE_WIDTH - MARGIN_H, cursorY, linePaint)
            cursorY += 10f
        }

        fun drawParagraph(text: String) {
            val layout = buildStaticLayout(text, bodyPaint, CONTENT_WIDTH)
            ensureSpace(layout.height + 8f)
            val canvas = currentPage!!.canvas
            canvas.save()
            canvas.translate(MARGIN_H, cursorY)
            layout.draw(canvas)
            canvas.restore()
            cursorY += layout.height + 8f
        }

        fun drawBullet(text: String) {
            val isRtl = BilingualTextNormalizer.containsArabic(text)
            val bulletText = "•  $text"
            val layout = buildStaticLayout(bulletText, bodyPaint, CONTENT_WIDTH - 14)
            ensureSpace(layout.height + 6f)
            val canvas = currentPage!!.canvas
            canvas.save()
            val xOffset = if (isRtl) MARGIN_H else MARGIN_H + 10f
            canvas.translate(xOffset, cursorY)
            layout.draw(canvas)
            canvas.restore()
            cursorY += layout.height + 5f
        }

        fun drawCalloutBox(label: String, body: String) {
            val labelLayout = buildStaticLayout(label.uppercase(Locale.getDefault()), calloutLabelPaint, CONTENT_WIDTH - 28)
            val bodyLayout = buildStaticLayout(body, bodyPaint, CONTENT_WIDTH - 28)
            val totalHeight = labelLayout.height + bodyLayout.height + 24f
            ensureSpace(totalHeight + 6f)

            val canvas = currentPage!!.canvas
            val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cardBeige }
            val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = terracotta }

            canvas.drawRoundRect(
                RectF(MARGIN_H, cursorY, PAGE_WIDTH - MARGIN_H, cursorY + totalHeight),
                8f,
                8f,
                boxPaint
            )
            canvas.drawRoundRect(
                RectF(MARGIN_H, cursorY, MARGIN_H + 4f, cursorY + totalHeight),
                2f,
                2f,
                barPaint
            )

            canvas.save()
            canvas.translate(MARGIN_H + 16f, cursorY + 10f)
            labelLayout.draw(canvas)
            canvas.translate(0f, labelLayout.height + 4f)
            bodyLayout.draw(canvas)
            canvas.restore()

            cursorY += totalHeight + 8f
        }

        fun drawDefinitionRow(term: String, definition: String) {
            val termLayout = buildStaticLayout(term, boldBodyPaint, CONTENT_WIDTH - 24)
            val defLayout = buildStaticLayout(definition, bodyPaint, CONTENT_WIDTH - 24)
            val boxHeight = termLayout.height + defLayout.height + 18f
            ensureSpace(boxHeight + 6f)

            val canvas = currentPage!!.canvas
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cardBeige }
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = hairline
                style = Paint.Style.STROKE
                strokeWidth = 1f
            }
            val rect = RectF(MARGIN_H, cursorY, PAGE_WIDTH - MARGIN_H, cursorY + boxHeight)
            canvas.drawRoundRect(rect, 8f, 8f, bgPaint)
            canvas.drawRoundRect(rect, 8f, 8f, borderPaint)

            canvas.save()
            canvas.translate(MARGIN_H + 12f, cursorY + 8f)
            termLayout.draw(canvas)
            canvas.translate(0f, termLayout.height + 3f)
            defLayout.draw(canvas)
            canvas.restore()

            cursorY += boxHeight + 6f
        }

        fun drawTable(headers: List<String>, rows: List<List<String>>) {
            val cols = headers.size.coerceAtLeast(1)
            val colWidth = CONTENT_WIDTH / cols
            val cellPadding = 6f

            fun drawRow(cells: List<String>, isHeader: Boolean) {
                val cellLayouts = (0 until cols).map { i ->
                    val text = cells.getOrNull(i).orEmpty()
                    buildStaticLayout(
                        text,
                        if (isHeader) boldBodyPaint else bodyPaint,
                        (colWidth - cellPadding * 2).toInt().coerceAtLeast(20)
                    )
                }
                val rowHeight = (cellLayouts.maxOfOrNull { it.height } ?: 16) + cellPadding * 2
                ensureSpace(rowHeight + 2f)

                val canvas = currentPage!!.canvas
                val bgPaint = Paint().apply {
                    color = if (isHeader) tableHeaderBg else Color.WHITE
                }
                val borderPaint = Paint().apply {
                    color = hairline
                    style = Paint.Style.STROKE
                    strokeWidth = 0.8f
                }

                for (i in 0 until cols) {
                    val left = MARGIN_H + i * colWidth
                    val right = left + colWidth
                    canvas.drawRect(left, cursorY, right, cursorY + rowHeight, bgPaint)
                    canvas.drawRect(left, cursorY, right, cursorY + rowHeight, borderPaint)
                    canvas.save()
                    canvas.translate(left + cellPadding, cursorY + cellPadding)
                    cellLayouts[i].draw(canvas)
                    canvas.restore()
                }
                cursorY += rowHeight
            }

            drawRow(headers, isHeader = true)
            rows.forEach { row -> drawRow(row, isHeader = false) }
        }

        private fun drawChrome(canvas: Canvas, number: Int) {
            val chromePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = mutedSlate
                textSize = 9.5f
                typeface = sansTypeface
            }
            val borderPaint = Paint().apply {
                color = hairline
                strokeWidth = 0.8f
            }
            canvas.drawText("johnGPT Study Notes · ${docTitle.take(48)}", MARGIN_H, 38f, chromePaint)
            canvas.drawLine(MARGIN_H, 46f, PAGE_WIDTH - MARGIN_H, 46f, borderPaint)
            canvas.drawLine(MARGIN_H, PAGE_HEIGHT - 40f, PAGE_WIDTH - MARGIN_H, PAGE_HEIGHT - 40f, borderPaint)
            canvas.drawText("Page $number", PAGE_WIDTH - MARGIN_H - 42f, PAGE_HEIGHT - 24f, chromePaint)
        }

        fun finish() {
            currentPage?.let {
                drawChrome(it.canvas, pageNumber)
                document.finishPage(it)
            }
            currentPage = null
        }
    }
}
