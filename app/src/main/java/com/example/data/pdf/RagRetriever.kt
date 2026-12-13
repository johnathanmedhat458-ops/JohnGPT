package com.example.data.pdf

import com.example.data.local.PdfChunkEntity
import com.example.data.model.PdfLanguage
import java.text.Normalizer
import kotlin.math.ln

object BilingualTextNormalizer {
    private val tashkeelRegex = Regex("[\\u0610-\\u061A\\u064B-\\u065F\\u0670\\u06D6-\\u06ED\\u0640]")
    private val punctuationRegex = Regex("[^\\p{L}\\p{N}\\s]+")
    private val multiSpaceRegex = Regex("\\s+")

    private val stopWords = setOf(
        "the", "and", "for", "with", "that", "this", "from", "are", "was", "were",
        "have", "has", "had", "into", "about", "what", "when", "where", "which",
        "who", "how", "why", "can", "could", "should", "would", "explain", "give",
        "tell", "please", "pdfs", "pdf", "document", "documents", "chapter",
        "في", "من", "على", "إلى", "الى", "عن", "مع", "هذا", "هذه", "ذلك", "تلك",
        "التي", "الذي", "الذين", "ما", "ماذا", "كيف", "لماذا", "هل", "أو", "او", "و",
        "ثم", "أن", "ان", "إن", "كان", "كانت", "يكون", "بين", "كل", "بعض", "اشرح"
    )

    fun normalizeRawPdfText(raw: String): String {
        val nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        return nfkc
            .replace("\u0000", "")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .lines()
            .joinToString("\n") { it.trimEnd() }
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    fun normalizeForSearch(text: String): String {
        val nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC)
        val noTashkeel = tashkeelRegex.replace(nfkc, "")
        val normalizedArabic = noTashkeel
            .replace('أ', 'ا')
            .replace('إ', 'ا')
            .replace('آ', 'ا')
            .replace('ٱ', 'ا')
            .replace('ة', 'ه')
            .replace('ى', 'ي')
            .replace('ؤ', 'و')
            .replace('ئ', 'ي')
            .lowercase()
        val cleaned = punctuationRegex.replace(normalizedArabic, " ")
        return multiSpaceRegex.replace(cleaned, " ").trim()
    }

    fun tokenize(text: String): List<String> {
        val normalized = normalizeForSearch(text)
        if (normalized.isBlank()) return emptyList()
        return normalized.split(" ")
            .asSequence()
            .filter { it.length >= 2 && it !in stopWords }
            .flatMap { token ->
                if (token.length >= 4 && token.startsWith("ال")) {
                    sequenceOf(token, token.removePrefix("ال"))
                } else {
                    sequenceOf(token)
                }
            }
            .toList()
    }

    fun detectLanguage(text: String): PdfLanguage {
        var arabicCount = 0
        var latinCount = 0
        for (ch in text) {
            when (ch.code) {
                in 0x0600..0x06FF, in 0x0750..0x077F, in 0x08A0..0x08FF -> arabicCount++
                in 'A'.code..'Z'.code, in 'a'.code..'z'.code -> latinCount++
            }
        }
        return when {
            arabicCount == 0 && latinCount == 0 -> PdfLanguage.UNKNOWN
            arabicCount > latinCount * 2 -> PdfLanguage.AR
            latinCount > arabicCount * 2 -> PdfLanguage.EN
            else -> PdfLanguage.MIXED
        }
    }

    fun containsArabic(text: String): Boolean =
        text.any { it.code in 0x0600..0x06FF || it.code in 0x0750..0x077F }
}

data class RetrievedChunk(
    val chunk: PdfChunkEntity,
    val score: Double
)

object RagRetriever {
    fun retrieveRelevantChunks(
        query: String,
        allChunks: List<PdfChunkEntity>,
        topK: Int = 10,
        targetPdfId: String? = null,
        pageRange: IntRange? = null
    ): List<RetrievedChunk> {
        val scoped = allChunks.filter { chunk ->
            (targetPdfId == null || chunk.pdfId == targetPdfId) &&
                (pageRange == null || chunk.pageNumber in pageRange)
        }
        if (scoped.isEmpty()) return emptyList()

        val queryTokens = BilingualTextNormalizer.tokenize(query)
        val normalizedQuery = BilingualTextNormalizer.normalizeForSearch(query)

        if (queryTokens.isEmpty()) {
            return sampleEvenly(scoped, topK)
        }

        val docCount = scoped.size.toDouble()
        val avgLen = scoped.map { it.normalizedText.length.coerceAtLeast(1) }.average().coerceAtLeast(1.0)
        val dfMap = mutableMapOf<String, Int>()
        val uniqueQueryTerms = queryTokens.distinct()

        for (term in uniqueQueryTerms) {
            var df = 0
            for (chunk in scoped) {
                if (chunk.normalizedText.contains(term)) {
                    df++
                }
            }
            dfMap[term] = df
        }

        val scored = scoped.map { chunk ->
            val text = chunk.normalizedText
            var score = 0.0

            if (normalizedQuery.length >= 6 && text.contains(normalizedQuery)) {
                score += 12.0
            }

            val words = if (text.isBlank()) emptyList() else text.split(" ")
            val dl = words.size.coerceAtLeast(1).toDouble()
            val tfCounts = mutableMapOf<String, Int>()
            for (w in words) {
                tfCounts[w] = (tfCounts[w] ?: 0) + 1
            }

            for (term in uniqueQueryTerms) {
                val df = dfMap[term] ?: 0
                if (df == 0) continue
                val idf = ln((docCount - df + 0.5) / (df + 0.5) + 1.0)

                val exactTf = tfCounts[term] ?: 0
                val partialMatches = if (exactTf > 0) exactTf else {
                    if (term.length >= 4 && text.contains(term)) 1 else 0
                }
                if (partialMatches > 0) {
                    val k1 = 1.5
                    val b = 0.75
                    val tfNorm = (partialMatches * (k1 + 1.0)) /
                        (partialMatches + k1 * (1.0 - b + b * (dl / (avgLen / 6.0).coerceAtLeast(1.0))))
                    score += idf * tfNorm
                }
            }

            RetrievedChunk(chunk, score)
        }

        val positive = scored.filter { it.score > 0.0 }
            .sortedByDescending { it.score }
            .take(topK)

        return if (positive.isNotEmpty()) positive else sampleEvenly(scoped, topK.coerceAtMost(6))
    }

    fun sampleEvenly(chunks: List<PdfChunkEntity>, limit: Int): List<RetrievedChunk> {
        if (chunks.isEmpty()) return emptyList()
        if (chunks.size <= limit) return chunks.map { RetrievedChunk(it, 1.0) }
        val step = chunks.size.toDouble() / limit
        return (0 until limit).map { i ->
            val idx = (i * step).toInt().coerceIn(0, chunks.lastIndex)
            RetrievedChunk(chunks[idx], 1.0)
        }
    }

    fun formatContextForPrompt(chunks: List<RetrievedChunk>): String {
        if (chunks.isEmpty()) return "NO_PDF_CONTENT_AVAILABLE"
        return chunks.joinToString("\n\n---\n\n") { item ->
            val c = item.chunk
            "[SOURCE pdfId=\"${c.pdfId}\" fileName=\"${c.fileName}\" page=${c.pageNumber}]\n${c.text}"
        }
    }
}
