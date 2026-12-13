package com.example.data.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Log
import com.example.data.local.LocalPdfSourceEntity
import com.example.data.local.PdfChunkEntity
import com.example.data.local.PdfIndexDao
import com.example.data.model.PdfLanguage
import com.example.data.model.PdfOriginType
import com.example.data.model.PdfProcessingStatus
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.FileOutputStream

private const val TAG = "PdfEngine"
private const val CHUNK_CHAR_LIMIT = 750
private const val CHUNK_OVERLAP = 130

class PdfEngine(
    private val context: Context,
    private val dao: PdfIndexDao
) {
    @Volatile
    private var pdfBoxInitialized = false

    private val ocrModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            }
        )
    }

    private fun ensurePdfBox() {
        if (!pdfBoxInitialized) {
            synchronized(this) {
                if (!pdfBoxInitialized) {
                    PDFBoxResourceLoader.init(context.applicationContext)
                    pdfBoxInitialized = true
                }
            }
        }
    }

    fun getPdfDirectory(userId: String): File {
        val dir = File(context.filesDir, "pdfs/$userId")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun resolveDisplayName(uri: Uri): String {
        var name = "study_document.pdf"
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) {
                name = cursor.getString(idx) ?: name
            }
        }
        return if (name.endsWith(".pdf", ignoreCase = true)) name else "$name.pdf"
    }

    suspend fun copyUriToLocalFile(userId: String, pdfId: String, uri: Uri): File =
        withContext(Dispatchers.IO) {
            val dest = File(getPdfDirectory(userId), "$pdfId.pdf")
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(dest).use { output ->
                    input.copyTo(output)
                }
            } ?: throw IllegalStateException("Unable to open selected PDF stream.")

            if (!isValidPdfFile(dest)) {
                dest.delete()
                throw IllegalArgumentException("The selected file is not a valid PDF document.")
            }
            dest
        }

    fun isValidPdfFile(file: File): Boolean {
        if (!file.exists() || file.length() < 5) return false
        return file.inputStream().use { stream ->
            val header = ByteArray(5)
            val read = stream.read(header)
            read == 5 && String(header, Charsets.US_ASCII) == "%PDF-"
        }
    }

    suspend fun indexPdfFile(
        userId: String,
        pdfId: String,
        slotIndex: Int,
        fileName: String,
        file: File,
        originType: PdfOriginType,
        originUrl: String? = null
    ): LocalPdfSourceEntity = withContext(Dispatchers.IO) {
        ensurePdfBox()
        val now = System.currentTimeMillis()
        val sizeBytes = file.length()

        val initialEntity = LocalPdfSourceEntity(
            pdfId = pdfId,
            userId = userId,
            slotIndex = slotIndex,
            fileName = fileName,
            localFilePath = file.absolutePath,
            fileSizeBytes = sizeBytes,
            pageCount = 0,
            language = PdfLanguage.UNKNOWN.name,
            status = PdfProcessingStatus.EXTRACTING.name,
            originType = originType.name,
            originUrl = originUrl,
            errorMessage = null,
            updatedAtMs = now
        )
        dao.upsertSource(initialEntity)

        try {
            val chunks = mutableListOf<PdfChunkEntity>()
            val fullSample = StringBuilder()
            var totalPages = 0
            val sparsePages = mutableListOf<Int>()

            PDDocument.load(file).use { doc ->
                totalPages = doc.numberOfPages
                val stripper = PDFTextStripper().apply {
                    sortByPosition = true
                }
                for (page in 1..totalPages) {
                    stripper.startPage = page
                    stripper.endPage = page
                    val rawText = stripper.getText(doc)
                    val normalized = BilingualTextNormalizer.normalizeRawPdfText(rawText)
                    if (normalized.length < 25) {
                        sparsePages.add(page)
                    } else {
                        if (fullSample.length < 4000) {
                            fullSample.append(normalized).append('\n')
                        }
                        splitIntoChunks(
                            userId = userId,
                            pdfId = pdfId,
                            fileName = fileName,
                            pageNumber = page,
                            text = normalized,
                            out = chunks
                        )
                    }
                }
            }

            // For scanned pages with no selectable text (up to first 12 sparse pages to stay fast),
            // attempt lightweight multimodal OCR via Gemini so scanned handouts remain searchable.
            if (sparsePages.isNotEmpty()) {
                val pagesToOcr = sparsePages.take(12)
                for (pageNum in pagesToOcr) {
                    val ocrText = extractPageWithGeminiOcr(file, pageNum)
                    if (ocrText.isNotBlank()) {
                        if (fullSample.length < 4000) {
                            fullSample.append(ocrText).append('\n')
                        }
                        splitIntoChunks(
                            userId = userId,
                            pdfId = pdfId,
                            fileName = fileName,
                            pageNumber = pageNum,
                            text = ocrText,
                            out = chunks
                        )
                    }
                }
            }

            dao.upsertSource(
                initialEntity.copy(
                    pageCount = totalPages,
                    status = PdfProcessingStatus.INDEXING.name,
                    updatedAtMs = System.currentTimeMillis()
                )
            )

            dao.deleteChunksForPdf(pdfId)
            if (chunks.isNotEmpty()) {
                chunks.chunked(200).forEach { batch ->
                    dao.insertChunks(batch)
                }
            }

            val detectedLang = BilingualTextNormalizer.detectLanguage(fullSample.toString())
            val readyEntity = initialEntity.copy(
                pageCount = totalPages,
                language = detectedLang.name,
                status = PdfProcessingStatus.READY.name,
                errorMessage = if (chunks.isEmpty()) {
                    "No selectable text extracted from this PDF."
                } else null,
                updatedAtMs = System.currentTimeMillis()
            )
            dao.upsertSource(readyEntity)
            readyEntity
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to index PDF $fileName", e)
            val errEntity = initialEntity.copy(
                status = PdfProcessingStatus.ERROR.name,
                errorMessage = e.localizedMessage ?: "PDF indexing failed.",
                updatedAtMs = System.currentTimeMillis()
            )
            dao.upsertSource(errEntity)
            errEntity
        }
    }

    private suspend fun extractPageWithGeminiOcr(file: File, pageOneBased: Int): String {
        val bitmap = renderPdfPage(file, pageOneBased - 1, maxWidthPx = 1100) ?: return ""
        return try {
            withTimeout(15_000L) {
                val prompt = content {
                    image(bitmap)
                    text(
                        "Transcribe all legible text (English or Arabic) on this PDF page verbatim. " +
                            "Do not add commentary or facts not shown on the page."
                    )
                }
                val response = ocrModel.generateContent(prompt)
                BilingualTextNormalizer.normalizeRawPdfText(response.text.orEmpty())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "OCR fallback skipped on page $pageOneBased: ${e.message}")
            ""
        } finally {
            bitmap.recycle()
        }
    }

    private fun splitIntoChunks(
        userId: String,
        pdfId: String,
        fileName: String,
        pageNumber: Int,
        text: String,
        out: MutableList<PdfChunkEntity>
    ) {
        if (text.length <= CHUNK_CHAR_LIMIT) {
            out.add(
                PdfChunkEntity(
                    userId = userId,
                    pdfId = pdfId,
                    fileName = fileName,
                    pageNumber = pageNumber,
                    chunkIndex = 0,
                    text = text,
                    normalizedText = BilingualTextNormalizer.normalizeForSearch(text)
                )
            )
            return
        }

        var start = 0
        var idx = 0
        while (start < text.length) {
            val end = (start + CHUNK_CHAR_LIMIT).coerceAtMost(text.length)
            val slice = text.substring(start, end).trim()
            if (slice.isNotEmpty()) {
                out.add(
                    PdfChunkEntity(
                        userId = userId,
                        pdfId = pdfId,
                        fileName = fileName,
                        pageNumber = pageNumber,
                        chunkIndex = idx++,
                        text = slice,
                        normalizedText = BilingualTextNormalizer.normalizeForSearch(slice)
                    )
                )
            }
            if (end >= text.length) break
            start = (end - CHUNK_OVERLAP).coerceAtLeast(start + 1)
        }
    }

    suspend fun renderPdfPage(file: File, pageZeroBased: Int, maxWidthPx: Int = 1400): Bitmap? =
        withContext(Dispatchers.IO) {
            if (!file.exists()) return@withContext null
            var descriptor: ParcelFileDescriptor? = null
            var renderer: PdfRenderer? = null
            try {
                descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                renderer = PdfRenderer(descriptor)
                if (pageZeroBased !in 0 until renderer.pageCount) return@withContext null
                renderer.openPage(pageZeroBased).use { page ->
                    val aspect = page.height.toFloat() / page.width.coerceAtLeast(1).toFloat()
                    val targetWidth = maxWidthPx.coerceAtLeast(400)
                    val targetHeight = (targetWidth * aspect).toInt().coerceAtLeast(400)
                    val bitmap = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to render PDF page $pageZeroBased", e)
                null
            } finally {
                try {
                    renderer?.close()
                } catch (_: Exception) {}
                try {
                    descriptor?.close()
                } catch (_: Exception) {}
            }
        }

    suspend fun getPdfPageCount(file: File): Int = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext 0
        var descriptor: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        try {
            descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(descriptor)
            renderer.pageCount
        } catch (e: Exception) {
            0
        } finally {
            try {
                renderer?.close()
            } catch (_: Exception) {}
            try {
                descriptor?.close()
            } catch (_: Exception) {}
        }
    }
}
