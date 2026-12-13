package com.example.ui

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ai.GeminiStudyEngine
import com.example.data.local.DefaultUrls
import com.example.data.local.LocalPdfSourceEntity
import com.example.data.local.PdfIndexDao
import com.example.data.local.SettingsRepository
import com.example.data.model.ChatMessage
import com.example.data.model.Citation
import com.example.data.model.Conversation
import com.example.data.model.ExamDifficulty
import com.example.data.model.ExamQuestion
import com.example.data.model.FeedbackRating
import com.example.data.model.PdfOriginType
import com.example.data.model.PdfProcessingStatus
import com.example.data.model.PdfSourceMeta
import com.example.data.model.QuestionType
import com.example.data.model.StructuredStudyNotes
import com.example.data.model.StudyExam
import com.example.data.model.StudySummary
import com.example.data.model.SummaryStyle
import com.example.data.model.TeachingMode
import com.example.data.model.ThemePreference
import com.example.data.pdf.GoogleDriveImporter
import com.example.data.pdf.PdfEngine
import com.example.data.pdf.RagRetriever
import com.example.data.pdf.RetrievedChunk
import com.example.data.pdf.StudyNotesPdfExporter
import com.example.data.remote.StudyRepository
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

private const val TAG = "StudyViewModel"
private const val MAX_PDF_SOURCES = 6

sealed interface DataState<out T> {
    data object Loading : DataState<Nothing>
    data class Success<T>(val data: T) : DataState<T>
    data class Error(val message: String) : DataState<Nothing>
}

data class PdfViewerTarget(
    val pdfId: String,
    val fileName: String,
    val filePath: String,
    val initialPage: Int,
    val totalPages: Int,
    val highlightedQuote: String? = null
)

data class ChatUiState(
    val activeConversationId: String? = null,
    val selectedTeachingMode: TeachingMode = TeachingMode.DEFAULT,
    val isStreaming: Boolean = false,
    val streamingText: String = "",
    val errorMessage: String? = null
)

data class SourcesUiState(
    val isImporting: Boolean = false,
    val importStatusText: String? = null,
    val errorMessage: String? = null
)

data class ExamUiState(
    val activeExamId: String? = null,
    val isGenerating: Boolean = false,
    val isSubmitting: Boolean = false,
    val oneQuestionAtATime: Boolean = true,
    val currentQuestionIndex: Int = 0,
    val draftAnswers: Map<Int, String> = emptyMap(),
    val reviewIncorrectOnly: Boolean = false,
    val errorMessage: String? = null
)

data class SummaryUiState(
    val isGenerating: Boolean = false,
    val streamingMarkdown: String = "",
    val activeSummary: StudySummary? = null,
    val generatedPdfFile: File? = null,
    val generatedPdfPageCount: Int = 0,
    val structuredNotes: StructuredStudyNotes? = null,
    val errorMessage: String? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
class StudyViewModel(
    private val appContext: Context,
    private val currentUserId: String,
    private val repository: StudyRepository,
    private val pdfDao: PdfIndexDao,
    private val pdfEngine: PdfEngine,
    private val driveImporter: GoogleDriveImporter,
    private val geminiEngine: GeminiStudyEngine,
    private val pdfExporter: StudyNotesPdfExporter,
    private val settingsRepository: SettingsRepository
) : ViewModel() {

    private val json = Json { ignoreUnknownKeys = true }

    val themePreference: StateFlow<ThemePreference> = settingsRepository.themePreference
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), ThemePreference.LIGHT)

    val driveFolderUrl: StateFlow<String> = settingsRepository.driveFolderUrl
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), DefaultUrls.COURSE_DRIVE_FOLDER)

    val sources: StateFlow<List<LocalPdfSourceEntity>> = pdfDao.observeSources(currentUserId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), emptyList())

    val conversationsState: StateFlow<DataState<List<Conversation>>> =
        repository.observeConversations(currentUserId)
            .map<List<Conversation>, DataState<List<Conversation>>> { DataState.Success(it) }
            .catch { error -> emit(handleFlowError("conversations", error)) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), DataState.Loading)

    private val _chatUiState = MutableStateFlow(ChatUiState())
    val chatUiState: StateFlow<ChatUiState> = _chatUiState.asStateFlow()

    val activeMessagesState: StateFlow<DataState<List<ChatMessage>>> =
        _chatUiState
            .map { it.activeConversationId }
            .flatMapLatest { convId ->
                if (convId.isNullOrBlank()) {
                    flowOf(DataState.Success(emptyList()))
                } else {
                    repository.observeMessages(currentUserId, convId)
                        .map<List<ChatMessage>, DataState<List<ChatMessage>>> { DataState.Success(it) }
                        .catch { error -> emit(handleFlowError("messages", error)) }
                }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), DataState.Success(emptyList()))

    private val _sourcesUiState = MutableStateFlow(SourcesUiState())
    val sourcesUiState: StateFlow<SourcesUiState> = _sourcesUiState.asStateFlow()

    val examsState: StateFlow<DataState<List<StudyExam>>> =
        repository.observeExams(currentUserId)
            .map<List<StudyExam>, DataState<List<StudyExam>>> { DataState.Success(it) }
            .catch { error -> emit(handleFlowError("exams", error)) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), DataState.Loading)

    private val _examUiState = MutableStateFlow(ExamUiState())
    val examUiState: StateFlow<ExamUiState> = _examUiState.asStateFlow()

    val summariesState: StateFlow<DataState<List<StudySummary>>> =
        repository.observeSummaries(currentUserId)
            .map<List<StudySummary>, DataState<List<StudySummary>>> { DataState.Success(it) }
            .catch { error -> emit(handleFlowError("summaries", error)) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), DataState.Loading)

    private val _summaryUiState = MutableStateFlow(SummaryUiState())
    val summaryUiState: StateFlow<SummaryUiState> = _summaryUiState.asStateFlow()

    private val _pdfViewerTarget = MutableStateFlow<PdfViewerTarget?>(null)
    val pdfViewerTarget: StateFlow<PdfViewerTarget?> = _pdfViewerTarget.asStateFlow()

    private val _autoImportRequested = MutableStateFlow(false)
    val autoImportRequested: StateFlow<Boolean> = _autoImportRequested.asStateFlow()

    init {
        viewModelScope.launch {
            if (pdfDao.getSources(currentUserId).isEmpty()) {
                _autoImportRequested.value = true
            }
        }
    }

    fun consumeAutoImportRequest() {
        _autoImportRequested.value = false
    }

    private fun <T> handleFlowError(label: String, error: Throwable): DataState<T> {
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val rootError = firestoreError ?: error
        Log.w(TAG, "Error observing $label", rootError)
        return DataState.Error(rootError.localizedMessage ?: "Failed to load $label.")
    }

    // ---------------- SETTINGS ----------------

    fun setThemePreference(pref: ThemePreference) {
        viewModelScope.launch { settingsRepository.setThemePreference(pref) }
    }

    fun saveDriveFolderUrl(url: String) {
        viewModelScope.launch { settingsRepository.setDriveFolderUrl(url) }
    }

    fun clearLocalPdfCache() {
        viewModelScope.launch {
            val current = pdfDao.getSources(currentUserId)
            current.forEach { src ->
                File(src.localFilePath).delete()
                repository.deleteSourceMeta(src.pdfId)
            }
            pdfDao.deleteAllChunksForUser(currentUserId)
            pdfDao.deleteAllSourcesForUser(currentUserId)
        }
    }

    // ---------------- SOURCES (MAX 6 PDFs) ----------------

    fun importDevicePdfs(uris: List<Uri>, replacePdfId: String? = null) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _sourcesUiState.update { it.copy(isImporting = true, errorMessage = null, importStatusText = "Preparing PDFs...") }
            try {
                val existing = pdfDao.getSources(currentUserId)
                if (replacePdfId != null) {
                    val target = existing.firstOrNull { it.pdfId == replacePdfId }
                    val uri = uris.first()
                    val fileName = pdfEngine.resolveDisplayName(uri)
                    val newPdfId = target?.pdfId ?: "pdf_${UUID.randomUUID().toString().replace("-", "").take(12)}"
                    val slot = target?.slotIndex ?: findFreeSlot(existing) ?: 0
                    _sourcesUiState.update { it.copy(importStatusText = "Replacing with $fileName...") }
                    val file = pdfEngine.copyUriToLocalFile(currentUserId, newPdfId, uri)
                    val indexed = pdfEngine.indexPdfFile(
                        userId = currentUserId,
                        pdfId = newPdfId,
                        slotIndex = slot,
                        fileName = fileName,
                        file = file,
                        originType = PdfOriginType.DEVICE
                    )
                    syncLocalSourceToFirestore(indexed)
                } else {
                    val availableSlots = MAX_PDF_SOURCES - existing.size
                    if (availableSlots <= 0) {
                        _sourcesUiState.update {
                            it.copy(
                                isImporting = false,
                                errorMessage = "Maximum of 6 PDFs reached. Remove or replace an existing PDF first."
                            )
                        }
                        return@launch
                    }

                    val toImport = uris.take(availableSlots)
                    var currentSources = existing
                    for ((idx, uri) in toImport.withIndex()) {
                        val slot = findFreeSlot(currentSources) ?: break
                        val pdfId = "pdf_${UUID.randomUUID().toString().replace("-", "").take(12)}"
                        val fileName = pdfEngine.resolveDisplayName(uri)
                        _sourcesUiState.update {
                            it.copy(importStatusText = "Indexing (${idx + 1}/${toImport.size}): $fileName")
                        }
                        val file = pdfEngine.copyUriToLocalFile(currentUserId, pdfId, uri)
                        val indexed = pdfEngine.indexPdfFile(
                            userId = currentUserId,
                            pdfId = pdfId,
                            slotIndex = slot,
                            fileName = fileName,
                            file = file,
                            originType = PdfOriginType.DEVICE
                        )
                        syncLocalSourceToFirestore(indexed)
                        currentSources = pdfDao.getSources(currentUserId)
                    }
                    if (uris.size > availableSlots) {
                        _sourcesUiState.update {
                            it.copy(errorMessage = "Imported $availableSlots PDF(s). Only 6 PDFs are allowed in your knowledge base.")
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Device PDF import failed", e)
                _sourcesUiState.update { it.copy(errorMessage = e.localizedMessage ?: "PDF import failed.") }
            } finally {
                _sourcesUiState.update { it.copy(isImporting = false, importStatusText = null) }
            }
        }
    }

    fun importFromGoogleDrive(url: String, accessToken: String? = null) {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank() || _sourcesUiState.value.isImporting) return
        viewModelScope.launch {
            settingsRepository.setDriveFolderUrl(cleanUrl)
            _sourcesUiState.update {
                it.copy(isImporting = true, errorMessage = null, importStatusText = "Connecting to Google Drive...")
            }
            try {
                val existing = pdfDao.getSources(currentUserId)
                val availableSlots = MAX_PDF_SOURCES - existing.size
                if (availableSlots <= 0) {
                    _sourcesUiState.update {
                        it.copy(
                            isImporting = false,
                            errorMessage = "Maximum of 6 PDFs reached. Remove or replace a PDF before importing."
                        )
                    }
                    return@launch
                }

                val remoteFiles = driveImporter.listFolderPdfs(cleanUrl, accessToken).getOrElse { err ->
                    _sourcesUiState.update {
                        it.copy(isImporting = false, errorMessage = err.localizedMessage ?: "Failed to read Google Drive link.")
                    }
                    return@launch
                }

                val existingDriveUrls = existing.mapNotNull { it.originUrl }.toSet()
                val candidates = remoteFiles.filter { it.sourceUrl !in existingDriveUrls }.take(availableSlots)
                if (candidates.isEmpty()) {
                    _sourcesUiState.update {
                        it.copy(
                            isImporting = false,
                            errorMessage = "All PDFs from this link are already loaded (or 6-PDF limit reached)."
                        )
                    }
                    return@launch
                }

                var currentSources = existing
                var importedCount = 0
                for ((i, remote) in candidates.withIndex()) {
                    val slot = findFreeSlot(currentSources) ?: break
                    val pdfId = "pdf_${UUID.randomUUID().toString().replace("-", "").take(12)}"
                    val destFile = File(pdfEngine.getPdfDirectory(currentUserId), "$pdfId.pdf")
                    _sourcesUiState.update {
                        it.copy(importStatusText = "Downloading (${i + 1}/${candidates.size}): ${remote.fileName}")
                    }
                    val downloaded = driveImporter.downloadPdf(remote, destFile, accessToken)
                    if (downloaded.isSuccess) {
                        val item = downloaded.getOrThrow()
                        _sourcesUiState.update {
                            it.copy(importStatusText = "Indexing (${i + 1}/${candidates.size}): ${item.fileName}")
                        }
                        val indexed = pdfEngine.indexPdfFile(
                            userId = currentUserId,
                            pdfId = pdfId,
                            slotIndex = slot,
                            fileName = item.fileName,
                            file = item.localFile,
                            originType = PdfOriginType.DRIVE,
                            originUrl = item.sourceUrl
                        )
                        syncLocalSourceToFirestore(indexed)
                        importedCount++
                        currentSources = pdfDao.getSources(currentUserId)
                    } else {
                        Log.w(TAG, "Skipped Drive file ${remote.fileName}: ${downloaded.exceptionOrNull()?.message}")
                    }
                }

                if (importedCount == 0) {
                    _sourcesUiState.update {
                        it.copy(
                            errorMessage = "Could not download PDFs from this Drive link. Ensure the folder is shared as 'Anyone with the link' or use Upload from Device."
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Drive import failed", e)
                _sourcesUiState.update { it.copy(errorMessage = e.localizedMessage ?: "Drive import failed.") }
            } finally {
                _sourcesUiState.update { it.copy(isImporting = false, importStatusText = null) }
            }
        }
    }

    fun removeSource(pdfId: String) {
        viewModelScope.launch {
            val source = pdfDao.getSourceById(pdfId)
            if (source != null) {
                File(source.localFilePath).delete()
            }
            pdfDao.deleteChunksForPdf(pdfId)
            pdfDao.deleteSource(pdfId)
            repository.deleteSourceMeta(pdfId)
        }
    }

    fun dismissSourcesError() {
        _sourcesUiState.update { it.copy(errorMessage = null) }
    }

    private fun findFreeSlot(existing: List<LocalPdfSourceEntity>): Int? {
        val used = existing.map { it.slotIndex }.toSet()
        return (0 until MAX_PDF_SOURCES).firstOrNull { it !in used }
    }

    private suspend fun syncLocalSourceToFirestore(entity: LocalPdfSourceEntity) {
        val meta = PdfSourceMeta(
            id = entity.pdfId,
            userId = entity.userId,
            slotIndex = entity.slotIndex,
            fileName = entity.fileName,
            fileSizeBytes = entity.fileSizeBytes,
            pageCount = entity.pageCount,
            language = entity.language,
            status = entity.status,
            originType = entity.originType,
            originUrl = entity.originUrl,
            errorMessage = entity.errorMessage
        )
        repository.syncSourceMeta(meta)
    }

    // ---------------- PDF VIEWER & CITATION JUMP ----------------

    fun openPdfViewer(pdfId: String, pageNumber: Int = 1, highlightedQuote: String? = null) {
        viewModelScope.launch {
            val source = pdfDao.getSourceById(pdfId)
                ?: pdfDao.getSources(currentUserId).firstOrNull()
            if (source == null) {
                _chatUiState.update { it.copy(errorMessage = "PDF file is no longer cached on this device.") }
                return@launch
            }
            val file = File(source.localFilePath)
            if (!file.exists()) {
                _chatUiState.update { it.copy(errorMessage = "PDF binary missing locally. Please re-import ${source.fileName}.") }
                return@launch
            }
            val totalPages = if (source.pageCount > 0) source.pageCount else pdfEngine.getPdfPageCount(file)
            _pdfViewerTarget.value = PdfViewerTarget(
                pdfId = source.pdfId,
                fileName = source.fileName,
                filePath = source.localFilePath,
                initialPage = pageNumber.coerceIn(1, totalPages.coerceAtLeast(1)),
                totalPages = totalPages.coerceAtLeast(1),
                highlightedQuote = highlightedQuote
            )
        }
    }

    fun openCitation(citation: Citation) {
        viewModelScope.launch {
            val all = pdfDao.getSources(currentUserId)
            val matched = all.firstOrNull { it.pdfId == citation.pdfId }
                ?: all.firstOrNull { it.fileName.equals(citation.fileName, ignoreCase = true) }
            if (matched != null) {
                openPdfViewer(matched.pdfId, citation.pageNumber, citation.quotedPassage)
            } else {
                _chatUiState.update { it.copy(errorMessage = "Source '${citation.fileName}' is not loaded on this device.") }
            }
        }
    }

    fun closePdfViewer() {
        _pdfViewerTarget.value = null
    }

    suspend fun renderPdfBitmap(filePath: String, pageZeroBased: Int) =
        pdfEngine.renderPdfPage(File(filePath), pageZeroBased)

    // ---------------- CHAT & HISTORY ----------------

    fun startNewChat() {
        _chatUiState.update {
            it.copy(
                activeConversationId = null,
                isStreaming = false,
                streamingText = "",
                errorMessage = null
            )
        }
    }

    fun selectConversation(conversationId: String) {
        _chatUiState.update {
            it.copy(
                activeConversationId = conversationId,
                isStreaming = false,
                streamingText = "",
                errorMessage = null
            )
        }
    }

    fun setTeachingMode(mode: TeachingMode) {
        _chatUiState.update { it.copy(selectedTeachingMode = mode) }
    }

    fun renameConversation(conversationId: String, newTitle: String) {
        viewModelScope.launch {
            val res = repository.renameConversation(conversationId, newTitle)
            if (res.isFailure) {
                _chatUiState.update {
                    it.copy(errorMessage = res.exceptionOrNull()?.localizedMessage ?: "Rename failed.")
                }
            }
        }
    }

    fun deleteConversation(conversationId: String) {
        viewModelScope.launch {
            if (_chatUiState.value.activeConversationId == conversationId) {
                startNewChat()
            }
            val res = repository.deleteConversation(conversationId)
            if (res.isFailure) {
                _chatUiState.update {
                    it.copy(errorMessage = res.exceptionOrNull()?.localizedMessage ?: "Delete failed.")
                }
            }
        }
    }

    fun sendChatMessage(rawPrompt: String) {
        val question = rawPrompt.trim()
        if (question.isBlank() || _chatUiState.value.isStreaming) return

        viewModelScope.launch {
            val readySources = pdfDao.getSources(currentUserId)
                .filter { it.status == PdfProcessingStatus.READY.name }
            if (readySources.isEmpty()) {
                _chatUiState.update {
                    it.copy(errorMessage = "Please upload or import at least 1 PDF in Sources first.")
                }
                return@launch
            }

            val mode = _chatUiState.value.selectedTeachingMode
            var convId = _chatUiState.value.activeConversationId
            if (convId == null) {
                val created = repository.createConversation(
                    title = question.take(56),
                    preview = question.take(120)
                )
                convId = created.getOrElse { err ->
                    _chatUiState.update { it.copy(errorMessage = err.localizedMessage ?: "Failed creating chat.") }
                    return@launch
                }
                _chatUiState.update { it.copy(activeConversationId = convId) }
            }

            val existingMessages = (activeMessagesState.value as? DataState.Success)?.data.orEmpty()
            repository.addMessage(
                conversationId = convId,
                role = "user",
                content = question,
                teachingMode = mode
            )
            repository.updateConversationPreview(convId, question)

            _chatUiState.update { it.copy(isStreaming = true, streamingText = "", errorMessage = null) }
            try {
                val allChunks = pdfDao.getAllChunksForUser(currentUserId)
                val retrieved = RagRetriever.retrieveRelevantChunks(
                    query = question,
                    allChunks = allChunks,
                    topK = 10
                )
                val result = geminiEngine.streamTutorAnswer(
                    question = question,
                    teachingMode = mode,
                    historyMessages = existingMessages,
                    retrievedChunks = retrieved,
                    onStreamingText = { partial ->
                        _chatUiState.update { it.copy(streamingText = partial) }
                    }
                )
                repository.addMessage(
                    conversationId = convId,
                    role = "model",
                    content = result.answerText,
                    teachingMode = mode,
                    citations = result.citations
                )
                repository.updateConversationPreview(convId, result.answerText.take(140))
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Tutor stream timed out", e)
                _chatUiState.update { it.copy(errorMessage = "Response timed out. Please try again.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Tutor stream failed", e)
                _chatUiState.update { it.copy(errorMessage = e.localizedMessage ?: "AI tutor request failed.") }
            } finally {
                _chatUiState.update { it.copy(isStreaming = false, streamingText = "") }
            }
        }
    }

    fun regenerateAnswer(modelMessage: ChatMessage) {
        val convId = _chatUiState.value.activeConversationId ?: return
        if (_chatUiState.value.isStreaming) return
        val messages = (activeMessagesState.value as? DataState.Success)?.data.orEmpty()
        val idx = messages.indexOfFirst { it.id == modelMessage.id }
        val precedingUser = messages.take(idx.coerceAtLeast(0)).lastOrNull { it.role == "user" } ?: return

        viewModelScope.launch {
            val mode = _chatUiState.value.selectedTeachingMode
            _chatUiState.update { it.copy(isStreaming = true, streamingText = "", errorMessage = null) }
            try {
                val allChunks = pdfDao.getAllChunksForUser(currentUserId)
                val retrieved = RagRetriever.retrieveRelevantChunks(
                    query = precedingUser.content,
                    allChunks = allChunks,
                    topK = 10
                )
                val historyBefore = messages.take((idx - 1).coerceAtLeast(0))
                val result = geminiEngine.streamTutorAnswer(
                    question = precedingUser.content,
                    teachingMode = mode,
                    historyMessages = historyBefore,
                    retrievedChunks = retrieved,
                    onStreamingText = { partial ->
                        _chatUiState.update { it.copy(streamingText = partial) }
                    }
                )
                repository.updateModelMessageContent(
                    conversationId = convId,
                    messageId = modelMessage.id,
                    content = result.answerText,
                    citations = result.citations,
                    teachingMode = mode
                )
            } catch (e: TimeoutCancellationException) {
                _chatUiState.update { it.copy(errorMessage = "Regeneration timed out. Please try again.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Regenerate failed", e)
                _chatUiState.update { it.copy(errorMessage = e.localizedMessage ?: "Regeneration failed.") }
            } finally {
                _chatUiState.update { it.copy(isStreaming = false, streamingText = "") }
            }
        }
    }

    fun setMessageFeedback(messageId: String, rating: FeedbackRating) {
        val convId = _chatUiState.value.activeConversationId ?: return
        viewModelScope.launch {
            repository.updateMessageFeedback(convId, messageId, rating)
        }
    }

    fun dismissChatError() {
        _chatUiState.update { it.copy(errorMessage = null) }
    }

    // ---------------- AI EXAM GENERATOR ----------------

    fun generateExam(
        targetPdfId: String?,
        topic: String,
        difficulty: ExamDifficulty,
        selectedTypes: List<QuestionType>,
        questionCount: Int,
        oneAtATime: Boolean
    ) {
        viewModelScope.launch {
            _examUiState.update {
                it.copy(
                    isGenerating = true,
                    errorMessage = null,
                    oneQuestionAtATime = oneAtATime,
                    currentQuestionIndex = 0,
                    draftAnswers = emptyMap(),
                    reviewIncorrectOnly = false
                )
            }
            try {
                val readySources = pdfDao.getSources(currentUserId)
                    .filter { it.status == PdfProcessingStatus.READY.name }
                if (readySources.isEmpty()) {
                    _examUiState.update {
                        it.copy(isGenerating = false, errorMessage = "Upload at least 1 PDF in Sources first.")
                    }
                    return@launch
                }

                val allChunks = pdfDao.getAllChunksForUser(currentUserId)
                val retrieved = if (topic.isBlank()) {
                    val scoped = if (targetPdfId == null) allChunks else allChunks.filter { it.pdfId == targetPdfId }
                    RagRetriever.sampleEvenly(scoped, 14)
                } else {
                    RagRetriever.retrieveRelevantChunks(
                        query = topic,
                        allChunks = allChunks,
                        topK = 14,
                        targetPdfId = targetPdfId
                    )
                }
                if (retrieved.isEmpty()) {
                    _examUiState.update {
                        it.copy(isGenerating = false, errorMessage = "No indexed PDF content found for that selection.")
                    }
                    return@launch
                }

                val scopeLabel = if (targetPdfId == null) {
                    "All ${readySources.size} PDFs"
                } else {
                    readySources.firstOrNull { it.pdfId == targetPdfId }?.fileName ?: "Selected PDF"
                }

                val (title, questions) = geminiEngine.generateExam(
                    sourceScopeLabel = scopeLabel,
                    topic = topic,
                    difficulty = difficulty,
                    questionTypes = selectedTypes,
                    questionCount = questionCount.coerceIn(3, 25),
                    retrievedChunks = retrieved
                )

                val exam = StudyExam(
                    userId = currentUserId,
                    title = title,
                    sourceScope = scopeLabel,
                    topic = topic,
                    difficulty = difficulty.name,
                    questionTypes = selectedTypes.map { it.name }.ifEmpty { listOf(QuestionType.MIXED.name) },
                    questions = questions.map { it.toMap() },
                    userAnswers = emptyMap(),
                    score = 0,
                    totalQuestions = questions.size,
                    correctCount = 0,
                    submitted = false
                )
                val createdId = repository.createExam(exam).getOrElse { err ->
                    _examUiState.update { it.copy(isGenerating = false, errorMessage = err.localizedMessage) }
                    return@launch
                }
                _examUiState.update { it.copy(activeExamId = createdId) }
            } catch (e: TimeoutCancellationException) {
                _examUiState.update { it.copy(errorMessage = "Exam generation timed out. Try fewer questions or retry.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Exam generation failed", e)
                _examUiState.update { it.copy(errorMessage = e.localizedMessage ?: "Failed to generate exam.") }
            } finally {
                _examUiState.update { it.copy(isGenerating = false) }
            }
        }
    }

    fun selectExam(examId: String?) {
        _examUiState.update {
            it.copy(
                activeExamId = examId,
                currentQuestionIndex = 0,
                draftAnswers = emptyMap(),
                reviewIncorrectOnly = false,
                errorMessage = null
            )
        }
    }

    fun setExamAnswer(questionIndex: Int, answer: String) {
        _examUiState.update { state ->
            state.copy(draftAnswers = state.draftAnswers + (questionIndex to answer))
        }
    }

    fun setExamQuestionIndex(index: Int) {
        _examUiState.update { it.copy(currentQuestionIndex = index.coerceAtLeast(0)) }
    }

    fun setExamLayoutMode(oneAtATime: Boolean) {
        _examUiState.update { it.copy(oneQuestionAtATime = oneAtATime) }
    }

    fun setReviewIncorrectOnly(onlyIncorrect: Boolean) {
        _examUiState.update { it.copy(reviewIncorrectOnly = onlyIncorrect) }
    }

    fun submitExam(exam: StudyExam) {
        if (exam.submitted || _examUiState.value.isSubmitting) return
        viewModelScope.launch {
            _examUiState.update { it.copy(isSubmitting = true, errorMessage = null) }
            try {
                val questions = exam.parsedQuestions()
                val answers = _examUiState.value.draftAnswers
                val openEndedToGrade = mutableListOf<Triple<Int, ExamQuestion, String>>()

                val preliminary = questions.mapIndexed { idx, q ->
                    val student = answers[idx].orEmpty().trim()
                    if (q.type == QuestionType.MCQ.name || q.type == QuestionType.TRUE_FALSE.name) {
                        val ok = student.equals(q.correctAnswer.trim(), ignoreCase = true)
                        q.copy(
                            isCorrect = ok,
                            gradingFeedback = if (ok) "Correct!" else "Correct answer: ${q.correctAnswer}"
                        )
                    } else {
                        openEndedToGrade.add(Triple(idx, q, student))
                        q
                    }
                }.toMutableList()

                if (openEndedToGrade.isNotEmpty()) {
                    val aiGraded = geminiEngine.gradeOpenEndedAnswers(openEndedToGrade)
                    for (res in aiGraded) {
                        if (res.questionIndex in preliminary.indices) {
                            preliminary[res.questionIndex] = preliminary[res.questionIndex].copy(
                                isCorrect = res.isCorrect,
                                gradingFeedback = res.feedback
                            )
                        }
                    }
                }

                val correctCount = preliminary.count { it.isCorrect == true }
                val score = if (preliminary.isEmpty()) 0 else ((correctCount * 100.0) / preliminary.size).toInt()
                val stringKeyedAnswers = answers.mapKeys { it.key.toString() }

                val res = repository.submitExam(
                    examId = exam.id,
                    userAnswers = stringKeyedAnswers,
                    gradedQuestions = preliminary,
                    score = score,
                    correctCount = correctCount
                )
                if (res.isFailure) {
                    _examUiState.update {
                        it.copy(errorMessage = res.exceptionOrNull()?.localizedMessage ?: "Failed to submit exam.")
                    }
                }
            } catch (e: TimeoutCancellationException) {
                _examUiState.update { it.copy(errorMessage = "Grading timed out. Please try submitting again.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Exam grading failed", e)
                _examUiState.update { it.copy(errorMessage = e.localizedMessage ?: "Grading failed.") }
            } finally {
                _examUiState.update { it.copy(isSubmitting = false) }
            }
        }
    }

    fun deleteExam(examId: String) {
        viewModelScope.launch {
            if (_examUiState.value.activeExamId == examId) {
                selectExam(null)
            }
            repository.deleteExam(examId)
        }
    }

    // ---------------- SUMMARIZER & PDF STUDY NOTES ----------------

    fun generateSummaryOrPdfNotes(
        targetPdfId: String?,
        topicOrChapter: String,
        startPage: Int?,
        endPage: Int?,
        style: SummaryStyle
    ) {
        viewModelScope.launch {
            _summaryUiState.update {
                it.copy(
                    isGenerating = true,
                    streamingMarkdown = "",
                    activeSummary = null,
                    generatedPdfFile = null,
                    generatedPdfPageCount = 0,
                    structuredNotes = null,
                    errorMessage = null
                )
            }
            try {
                val readySources = pdfDao.getSources(currentUserId)
                    .filter { it.status == PdfProcessingStatus.READY.name }
                if (readySources.isEmpty()) {
                    _summaryUiState.update {
                        it.copy(isGenerating = false, errorMessage = "Upload at least 1 PDF in Sources first.")
                    }
                    return@launch
                }

                val pageRange = if (targetPdfId != null && startPage != null && endPage != null && startPage <= endPage) {
                    startPage..endPage
                } else null

                val allChunks = pdfDao.getAllChunksForUser(currentUserId)
                val retrieved = if (topicOrChapter.isBlank()) {
                    val scoped = allChunks.filter {
                        (targetPdfId == null || it.pdfId == targetPdfId) &&
                            (pageRange == null || it.pageNumber in pageRange)
                    }
                    RagRetriever.sampleEvenly(scoped, 14)
                } else {
                    RagRetriever.retrieveRelevantChunks(
                        query = topicOrChapter,
                        allChunks = allChunks,
                        topK = 14,
                        targetPdfId = targetPdfId,
                        pageRange = pageRange
                    )
                }

                if (retrieved.isEmpty()) {
                    _summaryUiState.update {
                        it.copy(isGenerating = false, errorMessage = "No matching passages found in that PDF/page selection.")
                    }
                    return@launch
                }

                val sourceLabel = buildString {
                    val base = if (targetPdfId == null) {
                        "All ${readySources.size} PDFs"
                    } else {
                        readySources.firstOrNull { it.pdfId == targetPdfId }?.fileName ?: "Selected PDF"
                    }
                    append(base)
                    if (pageRange != null) append(" (pp. ${pageRange.first}-${pageRange.last})")
                }

                if (style == SummaryStyle.STUDY_NOTES_PDF) {
                    val notes = geminiEngine.generateStructuredStudyNotes(
                        scopeLabel = sourceLabel,
                        topicOrChapter = topicOrChapter,
                        retrievedChunks = retrieved
                    )
                    val markdown = buildMarkdownFromNotes(notes)
                    val exportFile = File(appContext.filesDir, "exports/notes_${System.currentTimeMillis()}.pdf")
                    val pdfFile = pdfExporter.exportToPdf(
                        notes = notes,
                        sourceNames = readySources.map { it.fileName },
                        outputFile = exportFile
                    )
                    val pageCount = pdfEngine.getPdfPageCount(pdfFile)
                    val notesJson = json.encodeToString(notes)
                    val saved = StudySummary(
                        userId = currentUserId,
                        title = notes.title.ifBlank { "Study Notes" },
                        sourceScope = sourceLabel,
                        style = style.name,
                        contentMarkdown = markdown,
                        structuredNotesJson = notesJson,
                        citations = notes.citations.map { it.toMap() }
                    )
                    val createdId = repository.createSummary(saved).getOrNull() ?: ""
                    _summaryUiState.update {
                        it.copy(
                            activeSummary = saved.copy(id = createdId),
                            streamingMarkdown = markdown,
                            generatedPdfFile = pdfFile,
                            generatedPdfPageCount = pageCount,
                            structuredNotes = notes
                        )
                    }
                } else {
                    val result = geminiEngine.streamSummary(
                        scopeLabel = sourceLabel,
                        topicOrChapter = topicOrChapter,
                        style = style,
                        retrievedChunks = retrieved,
                        onStreamingText = { partial ->
                            _summaryUiState.update { it.copy(streamingMarkdown = partial) }
                        }
                    )
                    val title = if (topicOrChapter.isNotBlank()) {
                        "${style.label}: $topicOrChapter"
                    } else {
                        "${style.label} — $sourceLabel"
                    }
                    val saved = StudySummary(
                        userId = currentUserId,
                        title = title.take(150),
                        sourceScope = sourceLabel,
                        style = style.name,
                        contentMarkdown = result.answerText,
                        citations = result.citations.map { it.toMap() }
                    )
                    val createdId = repository.createSummary(saved).getOrNull() ?: ""
                    _summaryUiState.update {
                        it.copy(
                            activeSummary = saved.copy(id = createdId),
                            streamingMarkdown = result.answerText
                        )
                    }
                }
            } catch (e: TimeoutCancellationException) {
                _summaryUiState.update { it.copy(errorMessage = "Summary generation timed out. Please try again.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Summary generation failed", e)
                _summaryUiState.update { it.copy(errorMessage = e.localizedMessage ?: "Failed to generate summary.") }
            } finally {
                _summaryUiState.update { it.copy(isGenerating = false) }
            }
        }
    }

    fun openSavedSummary(summary: StudySummary) {
        viewModelScope.launch {
            _summaryUiState.update {
                it.copy(
                    activeSummary = summary,
                    streamingMarkdown = summary.contentMarkdown,
                    generatedPdfFile = null,
                    generatedPdfPageCount = 0,
                    errorMessage = null
                )
            }
            val rawJson = summary.structuredNotesJson
            if (!rawJson.isNullOrBlank()) {
                try {
                    val notes = json.decodeFromString<StructuredStudyNotes>(rawJson)
                    val readySources = pdfDao.getSources(currentUserId)
                    val exportFile = File(appContext.filesDir, "exports/notes_${summary.id.ifBlank { "saved" }}.pdf")
                    val pdfFile = pdfExporter.exportToPdf(notes, readySources.map { it.fileName }, exportFile)
                    val pageCount = pdfEngine.getPdfPageCount(pdfFile)
                    _summaryUiState.update {
                        it.copy(
                            structuredNotes = notes,
                            generatedPdfFile = pdfFile,
                            generatedPdfPageCount = pageCount
                        )
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed rebuilding saved PDF notes", e)
                }
            }
        }
    }

    fun convertSummaryToPdfNotes(summary: StudySummary) {
        generateSummaryOrPdfNotes(
            targetPdfId = null,
            topicOrChapter = summary.title,
            startPage = null,
            endPage = null,
            style = SummaryStyle.STUDY_NOTES_PDF
        )
    }

    fun saveGeneratedPdfToUri(destinationUri: Uri, onComplete: (Boolean, String) -> Unit) {
        val file = _summaryUiState.value.generatedPdfFile
        if (file == null || !file.exists()) {
            onComplete(false, "No generated PDF ready to save.")
            return
        }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    appContext.contentResolver.openOutputStream(destinationUri)?.use { out ->
                        file.inputStream().use { input -> input.copyTo(out) }
                    } ?: throw IllegalStateException("Unable to open destination file.")
                }
                onComplete(true, "PDF study notes saved successfully.")
            } catch (e: Exception) {
                onComplete(false, e.localizedMessage ?: "Failed saving PDF.")
            }
        }
    }

    fun deleteSummary(summaryId: String) {
        viewModelScope.launch {
            if (_summaryUiState.value.activeSummary?.id == summaryId) {
                _summaryUiState.update { it.copy(activeSummary = null, streamingMarkdown = "", generatedPdfFile = null) }
            }
            repository.deleteSummary(summaryId)
        }
    }

    fun dismissSummaryError() {
        _summaryUiState.update { it.copy(errorMessage = null) }
    }

    private fun buildMarkdownFromNotes(notes: StructuredStudyNotes): String = buildString {
        appendLine("# ${notes.title}")
        if (notes.subtitle.isNotBlank()) appendLine("*${notes.subtitle}*")
        appendLine()
        if (notes.overview.isNotBlank()) {
            appendLine("## Overview")
            appendLine(notes.overview)
            appendLine()
        }
        if (notes.keyTakeaways.isNotEmpty()) {
            appendLine("## Key Highlights")
            notes.keyTakeaways.forEach { appendLine("- $it") }
            appendLine()
        }
        notes.sections.forEach { section ->
            appendLine("## ${section.heading}")
            if (section.summary.isNotBlank()) appendLine(section.summary)
            section.bulletPoints.forEach { appendLine("- $it") }
            if (section.highlightCallout.isNotBlank()) {
                appendLine("> **Important:** ${section.highlightCallout}")
            }
            appendLine()
        }
        if (notes.definitions.isNotEmpty()) {
            appendLine("## Key Definitions")
            notes.definitions.forEach { appendLine("- **${it.term}:** ${it.definition}") }
            appendLine()
        }
    }
}
