package com.example

import com.example.data.local.PdfChunkEntity
import com.example.data.pdf.BilingualTextNormalizer
import com.example.data.pdf.GoogleDriveImporter
import com.example.data.pdf.RagRetriever
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RagAndDriveUnitTest {

    @Test
    fun `arabic normalization unifies alef and strips diacritics`() {
        val raw = "أَهْلاً بِكُمْ فِي الفِيزْيَاءِ"
        val normalized = BilingualTextNormalizer.normalizeForSearch(raw)
        assertTrue(BilingualTextNormalizer.containsArabic(raw))
        assertTrue(normalized.contains("اهلا"))
        assertTrue(normalized.contains("الفيزياء"))
    }

    @Test
    fun `rag retriever ranks matching arabic and english chunks highest`() {
        val chunks = listOf(
            PdfChunkEntity(
                chunkId = 1L,
                userId = "u1",
                pdfId = "p1",
                fileName = "physics.pdf",
                pageNumber = 2,
                chunkIndex = 0,
                text = "Newton's second law states that force equals mass times acceleration (F = ma).",
                normalizedText = BilingualTextNormalizer.normalizeForSearch("Newton's second law states that force equals mass times acceleration (F = ma).")
            ),
            PdfChunkEntity(
                chunkId = 2L,
                userId = "u1",
                pdfId = "p2",
                fileName = "biology.pdf",
                pageNumber = 5,
                chunkIndex = 0,
                text = "عملية البناء الضوئي تحول الطاقة الضوئية إلى طاقة كيميائية في النباتات.",
                normalizedText = BilingualTextNormalizer.normalizeForSearch("عملية البناء الضوئي تحول الطاقة الضوئية إلى طاقة كيميائية في النباتات.")
            )
        )

        val enHits = RagRetriever.retrieveRelevantChunks("force mass acceleration", chunks, topK = 5)
        assertEquals(1, enHits.size)
        assertEquals("physics.pdf", enHits.first().chunk.fileName)

        val arHits = RagRetriever.retrieveRelevantChunks("ما هي عملية البناء الضوئي", chunks, topK = 5)
        assertEquals(1, arHits.size)
        assertEquals("biology.pdf", arHits.first().chunk.fileName)
    }

    @Test
    fun `drive importer parses folder and file ids accurately`() {
        val importer = GoogleDriveImporter()
        val folderUrl = "https://drive.google.com/drive/folders/1ZGpJTp0aw4ZAeFBncZgEg75n-Z7gG5ev?usp=drive_link"
        assertEquals("1ZGpJTp0aw4ZAeFBncZgEg75n-Z7gG5ev", importer.extractFolderId(folderUrl))

        val fileUrl = "https://drive.google.com/file/d/1AbC_dEf123456/view?usp=sharing"
        assertEquals("1AbC_dEf123456", importer.extractFileId(fileUrl))
    }
}
