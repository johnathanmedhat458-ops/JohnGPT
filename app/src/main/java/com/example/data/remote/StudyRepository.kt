package com.example.data.remote

import android.content.Context
import com.example.R
import com.example.data.model.ChatMessage
import com.example.data.model.Citation
import com.example.data.model.Conversation
import com.example.data.model.ExamQuestion
import com.example.data.model.FeedbackRating
import com.example.data.model.PdfSourceMeta
import com.example.data.model.StudyExam
import com.example.data.model.StudySummary
import com.example.data.model.TeachingMode
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.util.UUID

class StudyRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String =
        auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")

    private fun newFirestoreId(prefix: String): String =
        "${prefix}_${UUID.randomUUID().toString().replace("-", "").take(20)}"

    // ---------------- CONVERSATIONS ----------------

    fun observeConversations(userId: String): Flow<List<Conversation>> = flow {
        require(userId.isNotBlank()) { "User ID required" }
        val path = "users/$userId/conversations"
        emitAll(
            db.collection("users").document(userId).collection("conversations")
                .orderBy("updatedAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        Conversation::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun createConversation(title: String, preview: String = ""): Result<String> {
        val uid = auth.currentUser?.uid
            ?: return Result.failure(IllegalStateException("Sign in required."))
        val convId = newFirestoreId("conv")
        val path = "users/$uid/conversations/$convId"
        return try {
            val conv = Conversation(
                userId = uid,
                title = title.ifBlank { "New Study Chat" }.take(120),
                lastMessagePreview = preview.take(300)
            )
            db.document(path).set(conv.toCreateMap(uid)).await()
            Result.success(convId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun renameConversation(conversationId: String, newTitle: String): Result<Unit> {
        val uid = auth.currentUser?.uid
            ?: return Result.failure(IllegalStateException("Sign in required."))
        val clean = newTitle.trim().take(120)
        if (clean.isEmpty()) return Result.failure(IllegalArgumentException("Title cannot be empty"))
        val path = "users/$uid/conversations/$conversationId"
        return try {
            db.document(path).update(
                mapOf(
                    "title" to clean,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateConversationPreview(conversationId: String, preview: String): Result<Unit> {
        val uid = auth.currentUser?.uid
            ?: return Result.failure(IllegalStateException("Sign in required."))
        val path = "users/$uid/conversations/$conversationId"
        return try {
            db.document(path).update(
                mapOf(
                    "lastMessagePreview" to preview.take(300),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteConversation(conversationId: String): Result<Unit> {
        val uid = auth.currentUser?.uid
            ?: return Result.failure(IllegalStateException("Sign in required."))
        val convPath = "users/$uid/conversations/$conversationId"
        return try {
            val msgsSnap = db.document(convPath).collection("messages").get().await()
            for (doc in msgsSnap.documents) {
                doc.reference.delete().await()
            }
            db.document(convPath).delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, convPath)
            Result.failure(e)
        }
    }

    // ---------------- MESSAGES ----------------

    fun observeMessages(userId: String, conversationId: String): Flow<List<ChatMessage>> = flow {
        require(userId.isNotBlank() && conversationId.isNotBlank())
        val path = "users/$userId/conversations/$conversationId/messages"
        emitAll(
            db.collection("users").document(userId)
                .collection("conversations").document(conversationId)
                .collection("messages")
                .orderBy("createdAt", Query.Direction.ASCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        ChatMessage::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun addMessage(
        conversationId: String,
        role: String,
        content: String,
        teachingMode: TeachingMode,
        citations: List<Citation> = emptyList()
    ): Result<String> {
        val uid = auth.currentUser?.uid
            ?: return Result.failure(IllegalStateException("Sign in required."))
        val msgId = newFirestoreId("msg")
        val path = "users/$uid/conversations/$conversationId/messages/$msgId"
        return try {
            val msg = ChatMessage(
                userId = uid,
                conversationId = conversationId,
                role = role,
                content = content.ifBlank { " " }.take(30000),
                teachingMode = teachingMode.name,
                feedback = FeedbackRating.NONE.name,
                citations = citations.take(12).map { it.toMap() }
            )
            db.document(path).set(msg.toCreateMap(uid)).await()
            Result.success(msgId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateMessageFeedback(
        conversationId: String,
        messageId: String,
        rating: FeedbackRating
    ): Result<Unit> {
        val uid = auth.currentUser?.uid
            ?: return Result.failure(IllegalStateException("Sign in required."))
        val path = "users/$uid/conversations/$conversationId/messages/$messageId"
        return try {
            db.document(path).update(
                mapOf(
                    "feedback" to rating.name,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateModelMessageContent(
        conversationId: String,
        messageId: String,
        content: String,
        citations: List<Citation>,
        teachingMode: TeachingMode
    ): Result<Unit> {
        val uid = auth.currentUser?.uid
            ?: return Result.failure(IllegalStateException("Sign in required."))
        val path = "users/$uid/conversations/$conversationId/messages/$messageId"
        return try {
            db.document(path).update(
                mapOf(
                    "content" to content.ifBlank { " " }.take(30000),
                    "citations" to citations.take(12).map { it.toMap() },
                    "teachingMode" to teachingMode.name,
                    "feedback" to FeedbackRating.NONE.name,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    // ---------------- SOURCES ----------------

    suspend fun syncSourceMeta(meta: PdfSourceMeta): Result<Unit> {
        val uid = auth.currentUser?.uid
            ?: return Result.failure(IllegalStateException("Sign in required."))
        val docId = meta.id.ifBlank { return Result.failure(IllegalArgumentException("Source ID required")) }
        val path = "users/$uid/sources/$docId"
        return try {
            val docRef = db.document(path)
            val existing = docRef.get().await()
            if (existing.exists()) {
                val updateMap = mutableMapOf<String, Any>(
                    "slotIndex" to meta.slotIndex.coerceIn(0, 5),
                    "fileName" to meta.fileName.ifBlank { "document.pdf" }.take(255),
                    "fileSizeBytes" to meta.fileSizeBytes.coerceAtLeast(0L),
                    "pageCount" to meta.pageCount.coerceIn(0, 10000),
                    "language" to meta.language,
                    "status" to meta.status,
                    "originType" to meta.originType,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                meta.originUrl?.let { updateMap["originUrl"] = it.take(500) }
                meta.errorMessage?.let { updateMap["errorMessage"] = it.take(500) }
                docRef.update(updateMap).await()
            } else {
                docRef.set(meta.toCreateMap(uid)).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteSourceMeta(sourceId: String): Result<Unit> {
        val uid = auth.currentUser?.uid
            ?: return Result.failure(IllegalStateException("Sign in required."))
        val path = "users/$uid/sources/$sourceId"
        return try {
            db.document(path).delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    // ---------------- EXAMS ----------------

    fun observeExams(userId: String): Flow<List<StudyExam>> = flow {
        require(userId.isNotBlank())
        val path = "users/$userId/exams"
        emitAll(
            db.collection("users").document(userId).collection("exams")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        StudyExam::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun createExam(exam: StudyExam): Result<String> {
        val uid = auth.currentUser?.uid
            ?: return Result.failure(IllegalStateException("Sign in required."))
        val examId = newFirestoreId("exam")
        val path = "users/$uid/exams/$examId"
        return try {
            db.document(path).set(exam.toCreateMap(uid)).await()
            Result.success(examId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun submitExam(
        examId: String,
        userAnswers: Map<String, String>,
        gradedQuestions: List<ExamQuestion>,
        score: Int,
        correctCount: Int
    ): Result<Unit> {
        val uid = auth.currentUser?.uid
            ?: return Result.failure(IllegalStateException("Sign in required."))
        val path = "users/$uid/exams/$examId"
        return try {
            db.document(path).update(
                mapOf(
                    "userAnswers" to userAnswers,
                    "questions" to gradedQuestions.take(30).map { it.toMap() },
                    "score" to score.coerceIn(0, 100),
                    "correctCount" to correctCount.coerceIn(0, 30),
                    "submitted" to true,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteExam(examId: String): Result<Unit> {
        val uid = auth.currentUser?.uid
            ?: return Result.failure(IllegalStateException("Sign in required."))
        val path = "users/$uid/exams/$examId"
        return try {
            db.document(path).delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    // ---------------- SUMMARIES ----------------

    fun observeSummaries(userId: String): Flow<List<StudySummary>> = flow {
        require(userId.isNotBlank())
        val path = "users/$userId/summaries"
        emitAll(
            db.collection("users").document(userId).collection("summaries")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        StudySummary::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun createSummary(summary: StudySummary): Result<String> {
        val uid = auth.currentUser?.uid
            ?: return Result.failure(IllegalStateException("Sign in required."))
        val sumId = newFirestoreId("sum")
        val path = "users/$uid/summaries/$sumId"
        return try {
            db.document(path).set(summary.toCreateMap(uid)).await()
            Result.success(sumId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteSummary(summaryId: String): Result<Unit> {
        val uid = auth.currentUser?.uid
            ?: return Result.failure(IllegalStateException("Sign in required."))
        val path = "users/$uid/summaries/$summaryId"
        return try {
            db.document(path).delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }
}
