package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.HighlightOff
import androidx.compose.material.icons.outlined.Quiz
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.data.local.LocalPdfSourceEntity
import com.example.data.model.Citation
import com.example.data.model.ExamDifficulty
import com.example.data.model.ExamQuestion
import com.example.data.model.PdfProcessingStatus
import com.example.data.model.QuestionType
import com.example.data.model.StudyExam
import com.example.data.pdf.BilingualTextNormalizer
import com.example.ui.DataState
import com.example.ui.ExamUiState
import com.example.ui.components.CitationChipsRow
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExamGeneratorScreen(
    sources: List<LocalPdfSourceEntity>,
    examsState: DataState<List<StudyExam>>,
    uiState: ExamUiState,
    onGenerateExam: (String?, String, ExamDifficulty, List<QuestionType>, Int, Boolean) -> Unit,
    onSelectExam: (String?) -> Unit,
    onSetAnswer: (Int, String) -> Unit,
    onSetQuestionIndex: (Int) -> Unit,
    onSetLayoutMode: (Boolean) -> Unit,
    onSetReviewIncorrectOnly: (Boolean) -> Unit,
    onSubmitExam: (StudyExam) -> Unit,
    onDeleteExam: (String) -> Unit,
    onCitationClick: (Citation) -> Unit,
    modifier: Modifier = Modifier
) {
    val exams = (examsState as? DataState.Success)?.data.orEmpty()
    val activeExam = remember(exams, uiState.activeExamId) {
        exams.firstOrNull { it.id == uiState.activeExamId }
    }

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var targetPdfId by rememberSaveable { mutableStateOf<String?>(null) }
    var topicInput by rememberSaveable { mutableStateOf("") }
    var difficulty by rememberSaveable { mutableStateOf(ExamDifficulty.MEDIUM) }
    var questionCount by rememberSaveable { mutableIntStateOf(5) }
    var oneAtATime by rememberSaveable { mutableStateOf(true) }
    var enableTimer by rememberSaveable { mutableStateOf(false) }
    var timerMinutes by rememberSaveable { mutableIntStateOf(10) }
    val selectedTypes = remember { mutableStateListOf(QuestionType.MCQ, QuestionType.TRUE_FALSE) }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        if (activeExam != null) {
            ActiveExamSessionView(
                exam = activeExam,
                uiState = uiState,
                timerSecondsInitial = if (enableTimer && !activeExam.submitted) timerMinutes * 60 else 0,
                onBackToList = { onSelectExam(null) },
                onSetAnswer = onSetAnswer,
                onSetQuestionIndex = onSetQuestionIndex,
                onSetLayoutMode = onSetLayoutMode,
                onSetReviewIncorrectOnly = onSetReviewIncorrectOnly,
                onSubmit = { onSubmitExam(activeExam) },
                onCitationClick = onCitationClick
            )
        } else {
            Column(
                modifier = Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxSize()
            ) {
                TabRow(selectedTabIndex = selectedTab) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        text = { Text("Create Exam") }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = { Text("Saved Exams (${exams.size})") }
                    )
                }

                if (selectedTab == 0) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Text("AI Exam Generator", style = MaterialTheme.typography.headlineMedium)
                        Text(
                            text = "Every question, answer key, and explanation is generated strictly from your uploaded PDFs.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        if (uiState.errorMessage != null) {
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text(
                                    text = uiState.errorMessage,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(14.dp)
                                )
                            }
                        }

                        // PDF selector
                        val readySources = sources.filter { it.status == PdfProcessingStatus.READY.name }
                        Text("Source PDF Scope", style = MaterialTheme.typography.titleSmall)
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = targetPdfId == null,
                                onClick = { targetPdfId = null },
                                label = { Text("All PDFs (${readySources.size})") }
                            )
                            readySources.forEach { src ->
                                FilterChip(
                                    selected = targetPdfId == src.pdfId,
                                    onClick = { targetPdfId = src.pdfId },
                                    label = { Text(src.fileName, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                )
                            }
                        }

                        OutlinedTextField(
                            value = topicInput,
                            onValueChange = { topicInput = it },
                            label = { Text("Chapter or Topic (optional — English or Arabic)") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("exam_topic_input")
                        )

                        // Difficulty
                        Text("Difficulty", style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ExamDifficulty.entries.forEach { level ->
                                FilterChip(
                                    selected = difficulty == level,
                                    onClick = { difficulty = level },
                                    label = { Text(level.label) }
                                )
                            }
                        }

                        // Count
                        Text("Number of Questions", style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(5, 10, 15, 20).forEach { cnt ->
                                FilterChip(
                                    selected = questionCount == cnt,
                                    onClick = { questionCount = cnt },
                                    label = { Text("$cnt Qs") }
                                )
                            }
                        }

                        // Question Types
                        Text("Question Types", style = MaterialTheme.typography.titleSmall)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            QuestionType.entries.forEach { qt ->
                                val isSelected = selectedTypes.contains(qt)
                                FilterChip(
                                    selected = isSelected,
                                    onClick = {
                                        if (qt == QuestionType.MIXED) {
                                            selectedTypes.clear()
                                            selectedTypes.add(QuestionType.MIXED)
                                        } else {
                                            selectedTypes.remove(QuestionType.MIXED)
                                            if (isSelected && selectedTypes.size > 1) {
                                                selectedTypes.remove(qt)
                                            } else if (!isSelected) {
                                                selectedTypes.add(qt)
                                            }
                                        }
                                    },
                                    label = { Text(qt.label) }
                                )
                            }
                        }

                        // Layout & Optional Timer
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text("Exam Experience", style = MaterialTheme.typography.titleSmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(
                                        selected = oneAtATime,
                                        onClick = { oneAtATime = true },
                                        label = { Text("One Question at a Time") }
                                    )
                                    FilterChip(
                                        selected = !oneAtATime,
                                        onClick = { oneAtATime = false },
                                        label = { Text("All Questions") }
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(Icons.Outlined.Timer, contentDescription = null)
                                        Text("Optional Countdown Timer", style = MaterialTheme.typography.bodyMedium)
                                    }
                                    Switch(checked = enableTimer, onCheckedChange = { enableTimer = it })
                                }
                                if (enableTimer) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        listOf(5, 10, 20, 30).forEach { mins ->
                                            FilterChip(
                                                selected = timerMinutes == mins,
                                                onClick = { timerMinutes = mins },
                                                label = { Text("$mins min") }
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Button(
                            onClick = {
                                onGenerateExam(
                                    targetPdfId,
                                    topicInput,
                                    difficulty,
                                    selectedTypes.toList(),
                                    questionCount,
                                    oneAtATime
                                )
                            },
                            enabled = !uiState.isGenerating && readySources.isNotEmpty(),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                                .testTag("generate_exam_button")
                        ) {
                            if (uiState.isGenerating) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(Modifier.width(10.dp))
                                Text("Generating grounded exam...")
                            } else {
                                Icon(Icons.Outlined.Quiz, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("Generate Exam")
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (exams.isEmpty()) {
                            item {
                                Text(
                                    text = "No exams created yet. Switch to 'Create Exam' to build your first PDF-grounded quiz.",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            itemsIndexed(exams, key = { _, e -> e.id }) { _, exam ->
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(16.dp))
                                        .clickable { onSelectExam(exam.id) }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(exam.title, style = MaterialTheme.typography.titleMedium)
                                            Text(
                                                text = "${exam.sourceScope} · ${exam.totalQuestions} Qs · ${exam.parsedDifficulty().label}" +
                                                    if (exam.submitted) " · Score ${exam.score}%" else " · In Progress",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        IconButton(onClick = { onDeleteExam(exam.id) }) {
                                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete exam")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveExamSessionView(
    exam: StudyExam,
    uiState: ExamUiState,
    timerSecondsInitial: Int,
    onBackToList: () -> Unit,
    onSetAnswer: (Int, String) -> Unit,
    onSetQuestionIndex: (Int) -> Unit,
    onSetLayoutMode: (Boolean) -> Unit,
    onSetReviewIncorrectOnly: (Boolean) -> Unit,
    onSubmit: () -> Unit,
    onCitationClick: (Citation) -> Unit
) {
    val questions = remember(exam.questions) { exam.parsedQuestions() }
    var remainingSeconds by remember(exam.id, timerSecondsInitial) { mutableIntStateOf(timerSecondsInitial) }

    LaunchedEffect(exam.id, exam.submitted, timerSecondsInitial) {
        if (timerSecondsInitial > 0 && !exam.submitted) {
            while (remainingSeconds > 0 && !exam.submitted) {
                delay(1000L)
                remainingSeconds--
            }
            if (remainingSeconds == 0 && !exam.submitted) {
                onSubmit()
            }
        }
    }

    Column(
        modifier = Modifier
            .widthIn(max = 760.dp)
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onBackToList) { Text("← Exams") }
            Text(
                text = exam.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (timerSecondsInitial > 0 && !exam.submitted) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    val mins = remainingSeconds / 60
                    val secs = remainingSeconds % 60
                    Text(
                        text = "%02d:%02d".format(mins, secs),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        }

        if (exam.submitted) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Final Score: ${exam.score}%",
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Text(
                            text = "${exam.correctCount} of ${exam.totalQuestions} correct",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                    FilterChip(
                        selected = uiState.reviewIncorrectOnly,
                        onClick = { onSetReviewIncorrectOnly(!uiState.reviewIncorrectOnly) },
                        label = { Text("Incorrect Only") }
                    )
                }
            }
        } else {
            val answeredCount = uiState.draftAnswers.count { it.value.isNotBlank() }
            LinearProgressIndicator(
                progress = { if (questions.isEmpty()) 0f else answeredCount.toFloat() / questions.size },
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "$answeredCount / ${questions.size} answered",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = uiState.oneQuestionAtATime,
                        onClick = { onSetLayoutMode(true) },
                        label = { Text("One by One") }
                    )
                    FilterChip(
                        selected = !uiState.oneQuestionAtATime,
                        onClick = { onSetLayoutMode(false) },
                        label = { Text("All") }
                    )
                }
            }
        }

        if (uiState.errorMessage != null) {
            Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(10.dp)) {
                Text(
                    text = uiState.errorMessage,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        if (!exam.submitted && uiState.oneQuestionAtATime && questions.isNotEmpty()) {
            val idx = uiState.currentQuestionIndex.coerceIn(0, questions.lastIndex)
            val q = questions[idx]
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
            ) {
                ExamQuestionCard(
                    index = idx,
                    question = q,
                    submitted = false,
                    studentAnswer = uiState.draftAnswers[idx].orEmpty(),
                    onAnswerChanged = { onSetAnswer(idx, it) },
                    onCitationClick = onCitationClick
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                OutlinedButton(
                    onClick = { onSetQuestionIndex(idx - 1) },
                    enabled = idx > 0
                ) { Text("Previous") }
                if (idx < questions.lastIndex) {
                    Button(onClick = { onSetQuestionIndex(idx + 1) }) { Text("Next") }
                } else {
                    Button(
                        onClick = onSubmit,
                        enabled = !uiState.isSubmitting,
                        modifier = Modifier.testTag("submit_exam_button")
                    ) {
                        Text(if (uiState.isSubmitting) "Grading..." else "Submit Exam")
                    }
                }
            }
        } else {
            val indexedQuestions = questions.mapIndexed { idx, q -> idx to q }
                .let { list ->
                    if (exam.submitted && uiState.reviewIncorrectOnly) {
                        list.filter { it.second.isCorrect != true }
                    } else list
                }

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                itemsIndexed(indexedQuestions, key = { _, pair -> pair.first }) { _, (idx, q) ->
                    val savedAns = if (exam.submitted) {
                        exam.userAnswers[idx.toString()].orEmpty()
                    } else {
                        uiState.draftAnswers[idx].orEmpty()
                    }
                    ExamQuestionCard(
                        index = idx,
                        question = q,
                        submitted = exam.submitted,
                        studentAnswer = savedAns,
                        onAnswerChanged = { onSetAnswer(idx, it) },
                        onCitationClick = onCitationClick
                    )
                }
            }

            if (!exam.submitted) {
                Button(
                    onClick = onSubmit,
                    enabled = !uiState.isSubmitting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("submit_exam_button")
                ) {
                    if (uiState.isSubmitting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Grading Exam...")
                    } else {
                        Text("Submit Exam")
                    }
                }
            }
        }
    }
}

@Composable
private fun ExamQuestionCard(
    index: Int,
    question: ExamQuestion,
    submitted: Boolean,
    studentAnswer: String,
    onAnswerChanged: (String) -> Unit,
    onCitationClick: (Citation) -> Unit
) {
    val isRtl = remember(question.prompt) { BilingualTextNormalizer.containsArabic(question.prompt) }
    val typeLabel = remember(question.type) {
        QuestionType.entries.firstOrNull { it.name == question.type }?.label ?: question.type
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        CompositionLocalProvider(
            LocalLayoutDirection provides if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Q${index + 1} · $typeLabel",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (submitted) {
                        val correct = question.isCorrect == true
                        Icon(
                            imageVector = if (correct) Icons.Outlined.CheckCircle else Icons.Outlined.HighlightOff,
                            contentDescription = if (correct) "Correct" else "Incorrect",
                            tint = if (correct) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error
                        )
                    }
                }

                Text(text = question.prompt, style = MaterialTheme.typography.titleMedium)

                if (question.options.isNotEmpty()) {
                    question.options.forEach { option ->
                        val selected = studentAnswer.equals(option, ignoreCase = true)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(enabled = !submitted) { onAnswerChanged(option) }
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = if (!submitted) { { onAnswerChanged(option) } } else null,
                                enabled = !submitted
                            )
                            Text(
                                text = option,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                } else {
                    OutlinedTextField(
                        value = studentAnswer,
                        onValueChange = onAnswerChanged,
                        enabled = !submitted,
                        label = { Text("Your Answer") },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (submitted) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Correct Answer: ${question.correctAnswer}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.secondary
                            )
                            if (question.gradingFeedback.isNotBlank()) {
                                Text(
                                    text = question.gradingFeedback,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            if (question.explanation.isNotBlank()) {
                                Text(
                                    text = question.explanation,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                            CitationChipsRow(
                                citations = listOf(
                                    Citation(
                                        pdfId = question.pdfId,
                                        fileName = question.fileName,
                                        pageNumber = question.pageNumber,
                                        quotedPassage = question.quotedPassage
                                    )
                                ),
                                onCitationClick = onCitationClick
                            )
                        }
                    }
                }
            }
        }
    }
}
