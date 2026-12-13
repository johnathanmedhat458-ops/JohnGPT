package com.example.data.ai

import android.util.Log
import com.example.data.model.ChatMessage
import com.example.data.model.Citation
import com.example.data.model.ExamDifficulty
import com.example.data.model.ExamQuestion
import com.example.data.model.QuestionType
import com.example.data.model.StructuredStudyNotes
import com.example.data.model.StudyNoteDefinition
import com.example.data.model.StudyNoteSection
import com.example.data.model.StudyNoteTable
import com.example.data.model.SummaryStyle
import com.example.data.model.TeachingMode
import com.example.data.pdf.BilingualTextNormalizer
import com.example.data.pdf.RagRetriever
import com.example.data.pdf.RetrievedChunk
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

private const val TAG = "GeminiStudyEngine"
private const val PRIMARY_MODEL = "gemini-4-hydrogen"
private const val FALLBACK_MODEL = "gemini-3.5-flash-lite"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable", "overloaded", "high demand", "resource exhausted",
    "resource_exhausted", "quota", "rate limit", "too many requests", "deadline exceeded"
)

data class TutorStreamResult(
    val answerText: String,
    val citations: List<Citation>
)

data class OpenGradingResult(
    val questionIndex: Int,
    val isCorrect: Boolean,
    val feedback: String
)

class GeminiStudyEngine {
    private val tutorSystemInstruction = content {
        text(
            """
            You are johnGPT, a patient, scholarly, Claude-like personal AI study tutor.
            STRICT KNOWLEDGE RULES:
            1. You MUST answer factual study questions ONLY using the [SOURCE ...] passages provided in the prompt from the student's uploaded PDFs.
            2. NEVER invent facts, formulas, dates, names, or citations outside the provided PDF excerpts.
            3. If the provided PDF excerpts do NOT contain the information needed to answer the question, respond ONLY with:
               "I couldn't find this information in your uploaded PDFs."
               (If the student wrote in Arabic, respond: "لم أتمكن من العثور على هذه المعلومة في ملفات PDF المرفوعة.\n\nI couldn't find this information in your uploaded PDFs.")
            4. Clearly distinguish verbatim facts from the PDFs (e.g., "**From your PDFs:**") from your own helpful teaching analogies or step-by-step scaffolding (e.g., "**Tutor Explanation:**").
            5. Support both Arabic and English seamlessly, replying in the student's language unless asked otherwise.
            6. At the very end of every grounded factual answer (never on "couldn't find"), append a single compact block on a new line:
               <citations>[{"pdfId":"...","fileName":"...","pageNumber":1,"quotedPassage":"short exact quote"}]</citations>
               Only cite pdfId, fileName, and pageNumber values that appear verbatim in the [SOURCE ...] headers!
            """.trimIndent()
        )
    }

    private fun createTextModel(
        modelName: String,
        level: ThinkingLevel,
        systemInstruction: Content? = null
    ): GenerativeModel = Firebase.ai.generativeModel(
        modelName = modelName,
        generationConfig = generationConfig {
            thinkingConfig = thinkingConfig {
                thinkingLevel = level
            }
        },
        systemInstruction = systemInstruction
    )

    private val primaryTutorModel by lazy {
        createTextModel(PRIMARY_MODEL, ThinkingLevel.LOW, tutorSystemInstruction)
    }
    private val fallbackTutorModel by lazy {
        createTextModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, tutorSystemInstruction)
    }

    private val primarySummaryModel by lazy {
        createTextModel(PRIMARY_MODEL, ThinkingLevel.LOW)
    }
    private val fallbackSummaryModel by lazy {
        createTextModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL)
    }

    private val examSchema = Schema.obj(
        properties = mapOf(
            "examTitle" to Schema.string("Descriptive title for the generated exam"),
            "questions" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "type" to Schema.enumeration(
                            QuestionType.entries.filter { it != QuestionType.MIXED }.map { it.name },
                            "Question type"
                        ),
                        "prompt" to Schema.string("The question text in the PDF language or requested language"),
                        "options" to Schema.array(
                            items = Schema.string(),
                            description = "4 choices for MCQ, ['True','False'] for TRUE_FALSE, or empty list for open-ended"
                        ),
                        "correctAnswer" to Schema.string("The exact correct option or concise model answer from the PDF"),
                        "explanation" to Schema.string("Clear explanation grounded in the PDF"),
                        "fileName" to Schema.string("Exact fileName from the SOURCE header"),
                        "pageNumber" to Schema.integer("Exact page integer from the SOURCE header"),
                        "quotedPassage" to Schema.string("Short verbatim excerpt from the PDF supporting this question")
                    )
                ),
                description = "List of generated exam questions grounded strictly in the provided PDFs"
            )
        )
    )

    private fun examConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = examSchema
        maxOutputTokens = 8192
        thinkingConfig = thinkingConfig { thinkingLevel = level }
    }

    private val primaryExamModel by lazy {
        Firebase.ai.generativeModel(modelName = PRIMARY_MODEL, generationConfig = examConfig(ThinkingLevel.LOW))
    }
    private val fallbackExamModel by lazy {
        Firebase.ai.generativeModel(modelName = FALLBACK_MODEL, generationConfig = examConfig(ThinkingLevel.MINIMAL))
    }

    private val gradingSchema = Schema.obj(
        properties = mapOf(
            "results" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "questionIndex" to Schema.integer("0-based index of the question"),
                        "isCorrect" to Schema.boolean("True if student answer captures the core meaning of the model answer"),
                        "feedback" to Schema.string("Brief constructive feedback comparing student answer to the PDF answer")
                    )
                )
            )
        )
    )

    private fun gradingConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = gradingSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig { thinkingLevel = level }
    }

    private val primaryGradingModel by lazy {
        Firebase.ai.generativeModel(modelName = PRIMARY_MODEL, generationConfig = gradingConfig(ThinkingLevel.LOW))
    }
    private val fallbackGradingModel by lazy {
        Firebase.ai.generativeModel(modelName = FALLBACK_MODEL, generationConfig = gradingConfig(ThinkingLevel.MINIMAL))
    }

    private val notesSchema = Schema.obj(
        properties = mapOf(
            "title" to Schema.string("Clear study notes title"),
            "subtitle" to Schema.string("Scope or topic subtitle"),
            "overview" to Schema.string("Concise 1-paragraph overview strictly from the PDFs"),
            "keyTakeaways" to Schema.array(items = Schema.string(), description = "3-6 top high-yield takeaways"),
            "sections" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "heading" to Schema.string("Section heading"),
                        "summary" to Schema.string("Clear explanation from the PDFs"),
                        "bulletPoints" to Schema.array(items = Schema.string()),
                        "highlightCallout" to Schema.string("Important exam tip or key rule from the PDFs")
                    ),
                    optionalProperties = listOf("highlightCallout")
                )
            ),
            "definitions" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "term" to Schema.string("Key term"),
                        "definition" to Schema.string("Definition from the PDF")
                    )
                )
            ),
            "tables" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "caption" to Schema.string("Table title"),
                        "headers" to Schema.array(items = Schema.string()),
                        "rows" to Schema.array(items = Schema.array(items = Schema.string()))
                    )
                )
            ),
            "citations" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "fileName" to Schema.string(),
                        "pageNumber" to Schema.integer(),
                        "quotedPassage" to Schema.string()
                    )
                )
            )
        ),
        optionalProperties = listOf("tables")
    )

    private fun notesConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = notesSchema
        maxOutputTokens = 8192
        thinkingConfig = thinkingConfig { thinkingLevel = level }
    }

    private val primaryNotesModel by lazy {
        Firebase.ai.generativeModel(modelName = PRIMARY_MODEL, generationConfig = notesConfig(ThinkingLevel.LOW))
    }
    private val fallbackNotesModel by lazy {
        Firebase.ai.generativeModel(modelName = FALLBACK_MODEL, generationConfig = notesConfig(ThinkingLevel.MINIMAL))
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) throw e
            Log.w(TAG, "Primary model hit transient failure; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    suspend fun streamTutorAnswer(
        question: String,
        teachingMode: TeachingMode,
        historyMessages: List<ChatMessage>,
        retrievedChunks: List<RetrievedChunk>,
        onStreamingText: (String) -> Unit
    ): TutorStreamResult {
        if (retrievedChunks.isEmpty()) {
            val msg = if (BilingualTextNormalizer.containsArabic(question)) {
                "لم أتمكن من العثور على هذه المعلومة في ملفات PDF المرفوعة.\n\nI couldn't find this information in your uploaded PDFs."
            } else {
                "I couldn't find this information in your uploaded PDFs."
            }
            onStreamingText(msg)
            return TutorStreamResult(msg, emptyList())
        }

        val chatHistory = historyMessages.takeLast(8).map { msg ->
            content(if (msg.role == "user") "user" else "model") {
                text(msg.content.take(2500))
            }
        }

        val contextBlock = RagRetriever.formatContextForPrompt(retrievedChunks)
        val prompt = """
            TEACHING MODE: ${teachingMode.label} — ${teachingMode.instructionHint}

            RETRIEVED PDF EXCERPTS:
            $contextBlock

            STUDENT QUESTION:
            $question

            Remember: Answer ONLY using the PDF excerpts above. If the answer is missing, reply exactly "I couldn't find this information in your uploaded PDFs." Otherwise include <citations>[...]</citations> at the very end using only exact fileName and pageNumber values from [SOURCE ...].
        """.trimIndent()

        val rawResponse = runWithFallback(primaryTutorModel, fallbackTutorModel) { model ->
            val chat = model.startChat(history = chatHistory)
            val buffer = StringBuilder()
            chat.sendMessageStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                    val visible = stripCitationsTagPrefix(buffer.toString())
                    if (visible.isNotBlank()) {
                        onStreamingText(visible)
                    }
                }
            }
            buffer.toString()
        }

        val cleanAnswer = stripCitationsTagCompletely(rawResponse).trim()
        val parsedCitations = extractAndVerifyCitations(rawResponse, cleanAnswer, retrievedChunks)
        return TutorStreamResult(
            answerText = cleanAnswer.ifBlank { "I couldn't find this information in your uploaded PDFs." },
            citations = parsedCitations
        )
    }

    private fun stripCitationsTagPrefix(text: String): String {
        val idx = text.indexOf("<citations>")
        return if (idx >= 0) text.substring(0, idx).trimEnd() else text
    }

    private fun stripCitationsTagCompletely(text: String): String =
        text.replace(Regex("<citations>[\\s\\S]*?</citations>"), "")
            .replace(Regex("<citations>[\\s\\S]*$"), "")
            .trim()

    private fun extractAndVerifyCitations(
        rawResponse: String,
        cleanAnswer: String,
        retrievedChunks: List<RetrievedChunk>
    ): List<Citation> {
        if (cleanAnswer.contains("I couldn't find this information in your uploaded PDFs", ignoreCase = true)) {
            return emptyList()
        }

        val match = Regex("<citations>([\\s\\S]*?)</citations>").find(rawResponse)
        val verified = mutableListOf<Citation>()

        if (match != null) {
            val jsonPart = match.groupValues[1].trim()
            try {
                val array = JSONArray(jsonPart)
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val rawFile = obj.optString("fileName")
                    val rawPage = obj.optInt("pageNumber", -1)
                    val quote = obj.optString("quotedPassage")
                    val matchingChunk = retrievedChunks.firstOrNull {
                        it.chunk.fileName.equals(rawFile, ignoreCase = true) && it.chunk.pageNumber == rawPage
                    } ?: retrievedChunks.firstOrNull {
                        it.chunk.fileName.equals(rawFile, ignoreCase = true)
                    }
                    if (matchingChunk != null) {
                        verified.add(
                            Citation(
                                pdfId = matchingChunk.chunk.pdfId,
                                fileName = matchingChunk.chunk.fileName,
                                pageNumber = if (rawPage > 0) rawPage else matchingChunk.chunk.pageNumber,
                                quotedPassage = quote.ifBlank { matchingChunk.chunk.text.take(220) }
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed parsing citations JSON: ${e.message}")
            }
        }

        return verified.distinctBy { "${it.pdfId}#${it.pageNumber}" }.take(6)
    }

    suspend fun generateExam(
        sourceScopeLabel: String,
        topic: String,
        difficulty: ExamDifficulty,
        questionTypes: List<QuestionType>,
        questionCount: Int,
        retrievedChunks: List<RetrievedChunk>
    ): Pair<String, List<ExamQuestion>> {
        val typesList = if (questionTypes.contains(QuestionType.MIXED) || questionTypes.isEmpty()) {
            QuestionType.entries.filter { it != QuestionType.MIXED }.map { it.name }
        } else {
            questionTypes.map { it.name }
        }

        val contextBlock = RagRetriever.formatContextForPrompt(retrievedChunks)
        val prompt = """
            Generate an educational exam grounded STRICTLY in the following PDF excerpts.
            - Source scope: $sourceScopeLabel
            - Topic / Chapter focus: ${topic.ifBlank { "General coverage of provided excerpts" }}
            - Difficulty: ${difficulty.label}
            - Exact number of questions: $questionCount
            - Allowed question types (distribute across these): ${typesList.joinToString(", ")}
            - Rules:
              * Every single question, correct answer, explanation, fileName, pageNumber, and quotedPassage MUST come strictly from the provided [SOURCE ...] excerpts.
              * Never invent questions unrelated to the uploaded content.
              * Match the language of the topic or the source PDF (Arabic or English).
              * For MCQ, provide exactly 4 plausible options and set correctAnswer to the exact text of the right option.
              * For TRUE_FALSE, set options to ["True", "False"] (or ["صح", "خطأ"] if Arabic) and correctAnswer accordingly.
              * For open-ended types (COMPLETE, SHORT_ANSWER, SCIENTIFIC_TERM, GIVE_REASONS, WHAT_HAPPENS_IF), leave options as [] and provide a clear concise correctAnswer.

            PDF EXCERPTS:
            $contextBlock
        """.trimIndent()

        val jsonString = runWithFallback(primaryExamModel, fallbackExamModel) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                buffer.append(chunk.text.orEmpty())
            }
            buffer.toString()
        }

        if (jsonString.isBlank()) throw IllegalStateException("AI returned an empty exam response.")
        val root = JSONObject(jsonString)
        val title = root.optString("examTitle", "Study Exam: ${topic.ifBlank { sourceScopeLabel }}")
        val arr = root.getJSONArray("questions")
        val questions = (0 until arr.length()).map { idx ->
            val obj = arr.getJSONObject(idx)
            val optionsArr = obj.optJSONArray("options")
            val options = if (optionsArr != null) {
                (0 until optionsArr.length()).map { optionsArr.getString(it) }
            } else emptyList()

            val fileName = obj.optString("fileName")
            val pageNum = obj.optInt("pageNumber", 1)
            val matchedChunk = retrievedChunks.firstOrNull {
                it.chunk.fileName.equals(fileName, ignoreCase = true) && it.chunk.pageNumber == pageNum
            } ?: retrievedChunks.firstOrNull {
                it.chunk.fileName.equals(fileName, ignoreCase = true)
            } ?: retrievedChunks.first()

            ExamQuestion(
                id = "q_${idx + 1}",
                type = obj.optString("type", QuestionType.MCQ.name),
                prompt = obj.optString("prompt"),
                options = options,
                correctAnswer = obj.optString("correctAnswer"),
                explanation = obj.optString("explanation"),
                pdfId = matchedChunk.chunk.pdfId,
                fileName = matchedChunk.chunk.fileName,
                pageNumber = if (pageNum > 0) pageNum else matchedChunk.chunk.pageNumber,
                quotedPassage = obj.optString("quotedPassage").ifBlank { matchedChunk.chunk.text.take(200) }
            )
        }
        return title to questions
    }

    suspend fun gradeOpenEndedAnswers(
        items: List<Triple<Int, ExamQuestion, String>>
    ): List<OpenGradingResult> {
        if (items.isEmpty()) return emptyList()
        val payload = JSONArray().apply {
            items.forEach { (idx, q, studentAns) ->
                put(
                    JSONObject().apply {
                        put("questionIndex", idx)
                        put("prompt", q.prompt)
                        put("modelAnswer", q.correctAnswer)
                        put("sourceContext", q.quotedPassage)
                        put("studentAnswer", studentAns)
                    }
                )
            }
        }
        val prompt = """
            Grade the student's open-ended answers strictly against the modelAnswer and sourceContext from the PDF.
            Be fair to paraphrasing or Arabic/English equivalents as long as the scientific/factual meaning matches.
            Mark blank or off-topic answers as false.

            ITEMS TO GRADE:
            $payload
        """.trimIndent()

        val jsonString = runWithFallback(primaryGradingModel, fallbackGradingModel) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                buffer.append(chunk.text.orEmpty())
            }
            buffer.toString()
        }
        if (jsonString.isBlank()) {
            return items.map { (idx, q, ans) ->
                val ok = ans.trim().equals(q.correctAnswer.trim(), ignoreCase = true)
                OpenGradingResult(idx, ok, if (ok) "Matches model answer." else "Expected: ${q.correctAnswer}")
            }
        }
        val root = JSONObject(jsonString)
        val arr = root.getJSONArray("results")
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            OpenGradingResult(
                questionIndex = o.getInt("questionIndex"),
                isCorrect = o.getBoolean("isCorrect"),
                feedback = o.optString("feedback")
            )
        }
    }

    suspend fun streamSummary(
        scopeLabel: String,
        topicOrChapter: String,
        style: SummaryStyle,
        retrievedChunks: List<RetrievedChunk>,
        onStreamingText: (String) -> Unit
    ): TutorStreamResult {
        if (retrievedChunks.isEmpty()) {
            val msg = "I couldn't find this information in your uploaded PDFs."
            onStreamingText(msg)
            return TutorStreamResult(msg, emptyList())
        }

        val styleGuide = when (style) {
            SummaryStyle.SHORT -> "Write a crisp 150-250 word executive summary covering only the core thesis and main points."
            SummaryStyle.DETAILED -> "Write a thorough, well-structured summary with clear Markdown headings and subheadings preserving all important nuance."
            SummaryStyle.BULLETS -> "Organize everything into clean hierarchical bullet points grouped by subtopic."
            SummaryStyle.DEFINITIONS -> "Extract and define every important term, concept, and symbol found in the excerpts."
            SummaryStyle.KEY_FACTS -> "List key facts, rules, formulas, dates, and empirical findings in crisp numbered statements."
            SummaryStyle.EXAM_FOCUSED -> "Highlight high-yield exam topics, likely test traps, definitions, and cause-effect relationships."
            SummaryStyle.MIND_MAP -> "Create an indented hierarchical Mind Map outline (using clean tree indentation and Markdown headings/bullets)."
            SummaryStyle.STUDY_NOTES_PDF -> "Write comprehensive structured study notes with headings, bullets, definitions, and takeaways."
        }

        val contextBlock = RagRetriever.formatContextForPrompt(retrievedChunks)
        val prompt = """
            Create a study summary grounded STRICTLY in the provided PDF excerpts. Never invent facts not present in the excerpts.
            - Source scope: $scopeLabel
            - Topic / Chapter filter: ${topicOrChapter.ifBlank { "Full selection" }}
            - Style: ${style.label} — $styleGuide
            - Language: Match the primary language of the topic or PDF excerpts (Arabic or English).
            - At the very end, append <citations>[{"fileName":"...","pageNumber":1,"quotedPassage":"..."}]</citations> citing exact SOURCE headers.

            PDF EXCERPTS:
            $contextBlock
        """.trimIndent()

        val rawResponse = runWithFallback(primarySummaryModel, fallbackSummaryModel) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                    val visible = stripCitationsTagPrefix(buffer.toString())
                    if (visible.isNotBlank()) onStreamingText(visible)
                }
            }
            buffer.toString()
        }

        val clean = stripCitationsTagCompletely(rawResponse)
        val citations = extractAndVerifyCitations(rawResponse, clean, retrievedChunks)
        return TutorStreamResult(clean, citations)
    }

    suspend fun generateStructuredStudyNotes(
        scopeLabel: String,
        topicOrChapter: String,
        retrievedChunks: List<RetrievedChunk>
    ): StructuredStudyNotes {
        if (retrievedChunks.isEmpty()) {
            throw IllegalStateException("No indexed PDF content found for the selected scope.")
        }

        val contextBlock = RagRetriever.formatContextForPrompt(retrievedChunks)
        val prompt = """
            Generate structured, publication-grade PDF study notes grounded STRICTLY in the provided PDF excerpts.
            - Source scope: $scopeLabel
            - Requested topic/section: ${topicOrChapter.ifBlank { "Comprehensive Study Guide" }}
            - Preserve original factual meaning; never invent facts.
            - Match the language of the requested topic or source excerpts (supports Arabic and English).
            - Include a clear title, subtitle, concise overview, 3-6 keyTakeaways, well-organized sections (with optional highlightCallout), key definitions, and useful comparison tables where appropriate.
            - Populate citations with exact fileName, pageNumber, and short quotedPassage from the [SOURCE ...] headers.

            PDF EXCERPTS:
            $contextBlock
        """.trimIndent()

        val jsonString = runWithFallback(primaryNotesModel, fallbackNotesModel) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                buffer.append(chunk.text.orEmpty())
            }
            buffer.toString()
        }

        if (jsonString.isBlank()) throw IllegalStateException("AI returned empty study notes.")
        val root = JSONObject(jsonString)

        val takeaways = root.optJSONArray("keyTakeaways")?.let { arr ->
            (0 until arr.length()).map { arr.getString(it) }
        } ?: emptyList()

        val sections = root.optJSONArray("sections")?.let { arr ->
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val bullets = o.optJSONArray("bulletPoints")?.let { bArr ->
                    (0 until bArr.length()).map { bArr.getString(it) }
                } ?: emptyList()
                StudyNoteSection(
                    heading = o.optString("heading"),
                    summary = o.optString("summary"),
                    bulletPoints = bullets,
                    highlightCallout = o.optString("highlightCallout")
                )
            }
        } ?: emptyList()

        val definitions = root.optJSONArray("definitions")?.let { arr ->
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                StudyNoteDefinition(
                    term = o.optString("term"),
                    definition = o.optString("definition")
                )
            }
        } ?: emptyList()

        val tables = root.optJSONArray("tables")?.let { arr ->
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val headers = o.optJSONArray("headers")?.let { h ->
                    (0 until h.length()).map { h.getString(it) }
                } ?: emptyList()
                val rows = o.optJSONArray("rows")?.let { rArr ->
                    (0 until rArr.length()).map { rIdx ->
                        val rowArr = rArr.getJSONArray(rIdx)
                        (0 until rowArr.length()).map { rowArr.getString(it) }
                    }
                } ?: emptyList()
                StudyNoteTable(
                    caption = o.optString("caption"),
                    headers = headers,
                    rows = rows
                )
            }
        } ?: emptyList()

        val citations = root.optJSONArray("citations")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.getJSONObject(i)
                val fn = o.optString("fileName")
                val pg = o.optInt("pageNumber", 1)
                val matched = retrievedChunks.firstOrNull {
                    it.chunk.fileName.equals(fn, ignoreCase = true)
                }
                matched?.let {
                    Citation(
                        pdfId = it.chunk.pdfId,
                        fileName = it.chunk.fileName,
                        pageNumber = pg.coerceAtLeast(1),
                        quotedPassage = o.optString("quotedPassage").ifBlank { it.chunk.text.take(180) }
                    )
                }
            }
        }?.distinctBy { "${it.pdfId}#${it.pageNumber}" } ?: emptyList()

        return StructuredStudyNotes(
            title = root.optString("title", topicOrChapter.ifBlank { scopeLabel }),
            subtitle = root.optString("subtitle", scopeLabel),
            overview = root.optString("overview"),
            sections = sections,
            definitions = definitions,
            tables = tables,
            keyTakeaways = takeaways,
            citations = citations
        )
    }
}
