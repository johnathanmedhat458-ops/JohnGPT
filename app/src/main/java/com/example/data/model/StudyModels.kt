package com.example.data.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp
import kotlinx.serialization.Serializable

inline fun <reified T : Enum<T>> safeEnumValueOf(raw: String?, default: T): T =
    enumValues<T>().firstOrNull { it.name == raw } ?: default

enum class TeachingMode(val label: String, val instructionHint: String) {
    DEFAULT("Standard Tutor", "Be clear, balanced, patient, and structured."),
    EXPLAIN_SIMPLY("Explain Simply", "Explain as if teaching a beginner using simple, intuitive language."),
    STEP_BY_STEP("Step by Step", "Break the explanation into clear, numbered sequential steps."),
    PDF_EXAMPLES("PDF Examples", "Highlight concrete examples directly found inside the PDFs."),
    TERMINOLOGY("Terminology", "Define difficult technical or scientific terms clearly."),
    COMPARE_CONCEPTS("Compare Concepts", "Compare and contrast the concepts clearly, using a table or bullet list."),
    ASK_FOLLOW_UPS("Socratic Follow-ups", "Explain clearly and end with 2 thoughtful follow-up check questions based on the PDFs.")
}

enum class FeedbackRating { NONE, UP, DOWN }

enum class PdfLanguage { EN, AR, MIXED, UNKNOWN }

enum class PdfProcessingStatus(val label: String) {
    QUEUED("Queued"),
    EXTRACTING("Extracting text"),
    INDEXING("Indexing chunks"),
    READY("Ready"),
    ERROR("Error")
}

enum class PdfOriginType { DRIVE, DEVICE }

enum class ExamDifficulty(val label: String) {
    EASY("Easy"),
    MEDIUM("Medium"),
    HARD("Hard")
}

enum class QuestionType(val label: String) {
    MCQ("Multiple Choice"),
    TRUE_FALSE("True or False"),
    COMPLETE("Complete the Sentence"),
    SHORT_ANSWER("Short Answer"),
    SCIENTIFIC_TERM("Scientific Terms"),
    GIVE_REASONS("Give Reasons"),
    WHAT_HAPPENS_IF("What Happens If"),
    MIXED("Mixed Exam")
}

enum class SummaryStyle(val label: String, val description: String) {
    SHORT("Short Summary", "Concise high-level overview"),
    DETAILED("Detailed Summary", "Comprehensive breakdown preserving key nuance"),
    BULLETS("Bullet Points", "Scannable structured takeaways"),
    DEFINITIONS("Important Definitions", "Key terms and exact meanings from the PDFs"),
    KEY_FACTS("Key Facts", "Essential facts, dates, formulas, and rules"),
    EXAM_FOCUSED("Exam-Focused", "High-yield concepts likely to be tested"),
    MIND_MAP("Mind Map Outline", "Hierarchical tree of topics and subtopics"),
    STUDY_NOTES_PDF("Downloadable PDF Notes", "Formatted multi-page PDF study sheet")
}

enum class ThemePreference(val label: String) {
    SYSTEM("System Default"),
    LIGHT("Warm Paper Light"),
    DARK("Charcoal Ink Dark")
}

@Keep
@IgnoreExtraProperties
@Serializable
data class Citation(
    val pdfId: String = "",
    val fileName: String = "",
    val pageNumber: Int = 1,
    val quotedPassage: String = ""
) {
    fun toMap(): Map<String, Any> = mapOf(
        "pdfId" to pdfId,
        "fileName" to fileName,
        "pageNumber" to pageNumber,
        "quotedPassage" to quotedPassage.take(500)
    )
}

@Keep
@IgnoreExtraProperties
data class Conversation(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "New Study Chat",
    val lastMessagePreview: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun toCreateMap(uid: String): Map<String, Any> = mapOf(
        "userId" to uid,
        "title" to title.ifBlank { "New Study Chat" }.take(120),
        "lastMessagePreview" to lastMessagePreview.take(300),
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp()
    )
}

@Keep
@IgnoreExtraProperties
data class ChatMessage(
    @DocumentId val id: String = "",
    val userId: String = "",
    val conversationId: String = "",
    val role: String = "user",
    val content: String = "",
    val teachingMode: String = TeachingMode.DEFAULT.name,
    val feedback: String = FeedbackRating.NONE.name,
    val citations: List<Map<String, Any>> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun parsedCitations(): List<Citation> = citations.map { map ->
        Citation(
            pdfId = map["pdfId"] as? String ?: "",
            fileName = map["fileName"] as? String ?: "",
            pageNumber = (map["pageNumber"] as? Number)?.toInt() ?: 1,
            quotedPassage = map["quotedPassage"] as? String ?: ""
        )
    }

    fun parsedTeachingMode(): TeachingMode = safeEnumValueOf(teachingMode, TeachingMode.DEFAULT)
    fun parsedFeedback(): FeedbackRating = safeEnumValueOf(feedback, FeedbackRating.NONE)

    fun toCreateMap(uid: String): Map<String, Any> = mapOf(
        "userId" to uid,
        "conversationId" to conversationId,
        "role" to role,
        "content" to content.ifBlank { " " }.take(30000),
        "teachingMode" to teachingMode,
        "feedback" to feedback,
        "citations" to citations.take(12),
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp()
    )
}

@Keep
@IgnoreExtraProperties
data class PdfSourceMeta(
    @DocumentId val id: String = "",
    val userId: String = "",
    val slotIndex: Int = 0,
    val fileName: String = "",
    val fileSizeBytes: Long = 0L,
    val pageCount: Int = 0,
    val language: String = PdfLanguage.UNKNOWN.name,
    val status: String = PdfProcessingStatus.QUEUED.name,
    val originType: String = PdfOriginType.DEVICE.name,
    val originUrl: String? = null,
    val errorMessage: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun parsedLanguage(): PdfLanguage = safeEnumValueOf(language, PdfLanguage.UNKNOWN)
    fun parsedStatus(): PdfProcessingStatus = safeEnumValueOf(status, PdfProcessingStatus.QUEUED)
    fun parsedOriginType(): PdfOriginType = safeEnumValueOf(originType, PdfOriginType.DEVICE)

    fun toCreateMap(uid: String): Map<String, Any> {
        val raw = mutableMapOf<String, Any?>(
            "userId" to uid,
            "slotIndex" to slotIndex.coerceIn(0, 5),
            "fileName" to fileName.ifBlank { "document.pdf" }.take(255),
            "fileSizeBytes" to fileSizeBytes.coerceAtLeast(0L),
            "pageCount" to pageCount.coerceIn(0, 10000),
            "language" to language,
            "status" to status,
            "originType" to originType,
            "originUrl" to originUrl?.take(500),
            "errorMessage" to errorMessage?.take(500),
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        @Suppress("UNCHECKED_CAST")
        return raw.filterValues { it != null } as Map<String, Any>
    }
}

@Serializable
data class ExamQuestion(
    val id: String = "",
    val type: String = QuestionType.MCQ.name,
    val prompt: String = "",
    val options: List<String> = emptyList(),
    val correctAnswer: String = "",
    val explanation: String = "",
    val pdfId: String = "",
    val fileName: String = "",
    val pageNumber: Int = 1,
    val quotedPassage: String = "",
    val isCorrect: Boolean? = null,
    val gradingFeedback: String = ""
) {
    fun toMap(): Map<String, Any> = mapOf(
        "id" to id,
        "type" to type,
        "prompt" to prompt,
        "options" to options,
        "correctAnswer" to correctAnswer,
        "explanation" to explanation,
        "pdfId" to pdfId,
        "fileName" to fileName,
        "pageNumber" to pageNumber,
        "quotedPassage" to quotedPassage.take(400),
        "gradingFeedback" to gradingFeedback
    ).let { base ->
        if (isCorrect != null) base + ("isCorrect" to isCorrect) else base
    }

    companion object {
        fun fromMap(map: Map<String, Any?>): ExamQuestion {
            val rawOptions = (map["options"] as? List<*>)?.mapNotNull { it as? String } ?: emptyList()
            return ExamQuestion(
                id = map["id"] as? String ?: "",
                type = map["type"] as? String ?: QuestionType.MCQ.name,
                prompt = map["prompt"] as? String ?: "",
                options = rawOptions,
                correctAnswer = map["correctAnswer"] as? String ?: "",
                explanation = map["explanation"] as? String ?: "",
                pdfId = map["pdfId"] as? String ?: "",
                fileName = map["fileName"] as? String ?: "",
                pageNumber = (map["pageNumber"] as? Number)?.toInt() ?: 1,
                quotedPassage = map["quotedPassage"] as? String ?: "",
                isCorrect = map["isCorrect"] as? Boolean,
                gradingFeedback = map["gradingFeedback"] as? String ?: ""
            )
        }
    }
}

@Keep
@IgnoreExtraProperties
data class StudyExam(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val sourceScope: String = "",
    val topic: String = "",
    val difficulty: String = ExamDifficulty.MEDIUM.name,
    val questionTypes: List<String> = emptyList(),
    val questions: List<Map<String, Any>> = emptyList(),
    val userAnswers: Map<String, String> = emptyMap(),
    val score: Int = 0,
    val totalQuestions: Int = 0,
    val correctCount: Int = 0,
    val submitted: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun parsedQuestions(): List<ExamQuestion> = questions.map { ExamQuestion.fromMap(it) }
    fun parsedDifficulty(): ExamDifficulty = safeEnumValueOf(difficulty, ExamDifficulty.MEDIUM)

    fun toCreateMap(uid: String): Map<String, Any> = mapOf(
        "userId" to uid,
        "title" to title.ifBlank { "Study Exam" }.take(150),
        "sourceScope" to sourceScope.ifBlank { "All PDFs" }.take(150),
        "topic" to topic.take(200),
        "difficulty" to difficulty,
        "questionTypes" to questionTypes.take(8),
        "questions" to questions.take(30),
        "userAnswers" to userAnswers,
        "score" to score.coerceIn(0, 100),
        "totalQuestions" to totalQuestions.coerceIn(1, 30),
        "correctCount" to correctCount.coerceIn(0, 30),
        "submitted" to submitted,
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp()
    )
}

@Keep
@IgnoreExtraProperties
data class StudySummary(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val sourceScope: String = "",
    val style: String = SummaryStyle.DETAILED.name,
    val contentMarkdown: String = "",
    val structuredNotesJson: String? = null,
    val citations: List<Map<String, Any>> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun parsedStyle(): SummaryStyle = safeEnumValueOf(style, SummaryStyle.DETAILED)
    fun parsedCitations(): List<Citation> = citations.map { map ->
        Citation(
            pdfId = map["pdfId"] as? String ?: "",
            fileName = map["fileName"] as? String ?: "",
            pageNumber = (map["pageNumber"] as? Number)?.toInt() ?: 1,
            quotedPassage = map["quotedPassage"] as? String ?: ""
        )
    }

    fun toCreateMap(uid: String): Map<String, Any> {
        val raw = mutableMapOf<String, Any?>(
            "userId" to uid,
            "title" to title.ifBlank { "Study Summary" }.take(150),
            "sourceScope" to sourceScope.ifBlank { "All PDFs" }.take(150),
            "style" to style,
            "contentMarkdown" to contentMarkdown.ifBlank { " " }.take(40000),
            "structuredNotesJson" to structuredNotesJson?.take(60000),
            "citations" to citations.take(20),
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        @Suppress("UNCHECKED_CAST")
        return raw.filterValues { it != null } as Map<String, Any>
    }
}

@Serializable
data class StructuredStudyNotes(
    val title: String = "",
    val subtitle: String = "",
    val overview: String = "",
    val sections: List<StudyNoteSection> = emptyList(),
    val definitions: List<StudyNoteDefinition> = emptyList(),
    val tables: List<StudyNoteTable> = emptyList(),
    val keyTakeaways: List<String> = emptyList(),
    val citations: List<Citation> = emptyList()
)

@Serializable
data class StudyNoteSection(
    val heading: String = "",
    val summary: String = "",
    val bulletPoints: List<String> = emptyList(),
    val highlightCallout: String = ""
)

@Serializable
data class StudyNoteDefinition(
    val term: String = "",
    val definition: String = ""
)

@Serializable
data class StudyNoteTable(
    val caption: String = "",
    val headers: List<String> = emptyList(),
    val rows: List<List<String>> = emptyList()
)
