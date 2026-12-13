package com.example.ui.screens

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Summarize
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.data.local.LocalPdfSourceEntity
import com.example.data.model.Citation
import com.example.data.model.PdfProcessingStatus
import com.example.data.model.StudySummary
import com.example.data.model.SummaryStyle
import com.example.ui.DataState
import com.example.ui.SummaryUiState
import com.example.ui.components.CitationChipsRow
import com.example.ui.components.MarkdownMessage
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SummarizerScreen(
    sources: List<LocalPdfSourceEntity>,
    summariesState: DataState<List<StudySummary>>,
    uiState: SummaryUiState,
    renderPdfPage: suspend (String, Int) -> Bitmap?,
    onGenerate: (String?, String, Int?, Int?, SummaryStyle) -> Unit,
    onOpenSaved: (StudySummary) -> Unit,
    onConvertToPdfNotes: (StudySummary) -> Unit,
    onSavePdfToUri: (Uri, (Boolean, String) -> Unit) -> Unit,
    onDeleteSummary: (String) -> Unit,
    onCitationClick: (Citation) -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val readySources = remember(sources) {
        sources.filter { it.status == PdfProcessingStatus.READY.name }
    }
    val savedSummaries = (summariesState as? DataState.Success)?.data.orEmpty()

    var targetPdfId by rememberSaveable { mutableStateOf<String?>(null) }
    var topicOrChapter by rememberSaveable { mutableStateOf("") }
    var startPageText by rememberSaveable { mutableStateOf("") }
    var endPageText by rememberSaveable { mutableStateOf("") }
    var selectedStyle by rememberSaveable { mutableStateOf(SummaryStyle.DETAILED) }

    val savePdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        if (uri != null) {
            onSavePdfToUri(uri) { _, msg ->
                scope.launch { snackbarHostState.showSnackbar(msg) }
            }
        }
    }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("AI Summarizer & PDF Notes", style = MaterialTheme.typography.headlineMedium)
            Text(
                text = "Summarize an entire PDF, chapter, topic, or page range—or export publication-grade downloadable PDF study notes.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (uiState.errorMessage != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = uiState.errorMessage,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onDismissError) { Text("OK") }
                    }
                }
            }

            // Scope
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Source Scope", style = MaterialTheme.typography.titleSmall)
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

                    if (targetPdfId != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(
                                value = startPageText,
                                onValueChange = { startPageText = it.filter(Char::isDigit) },
                                label = { Text("From Page") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = endPageText,
                                onValueChange = { endPageText = it.filter(Char::isDigit) },
                                label = { Text("To Page") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    OutlinedTextField(
                        value = topicOrChapter,
                        onValueChange = { topicOrChapter = it },
                        label = { Text("Chapter or Topic (English or Arabic)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("summary_topic_input")
                    )

                    Text("Summary Format", style = MaterialTheme.typography.titleSmall)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        SummaryStyle.entries.forEach { style ->
                            FilterChip(
                                selected = selectedStyle == style,
                                onClick = { selectedStyle = style },
                                label = { Text(style.label) }
                            )
                        }
                    }

                    Button(
                        onClick = {
                            onGenerate(
                                targetPdfId,
                                topicOrChapter,
                                startPageText.toIntOrNull(),
                                endPageText.toIntOrNull(),
                                selectedStyle
                            )
                        },
                        enabled = !uiState.isGenerating && readySources.isNotEmpty(),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("generate_summary_button")
                    ) {
                        if (uiState.isGenerating) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (selectedStyle == SummaryStyle.STUDY_NOTES_PDF) {
                                    "Crafting PDF study notes..."
                                } else {
                                    "Summarizing..."
                                }
                            )
                        } else {
                            Icon(
                                if (selectedStyle == SummaryStyle.STUDY_NOTES_PDF) {
                                    Icons.Outlined.PictureAsPdf
                                } else {
                                    Icons.Outlined.Summarize
                                },
                                contentDescription = null
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (selectedStyle == SummaryStyle.STUDY_NOTES_PDF) {
                                    "Generate PDF Study Notes"
                                } else {
                                    "Generate Summary"
                                }
                            )
                        }
                    }
                }
            }

            // Generated PDF Preview + Download Card
            val pdfFile = uiState.generatedPdfFile
            if (pdfFile != null && pdfFile.exists() && uiState.generatedPdfPageCount > 0) {
                GeneratedPdfPreviewCard(
                    pdfFile = pdfFile,
                    totalPages = uiState.generatedPdfPageCount,
                    title = uiState.activeSummary?.title ?: "johnGPT_Study_Notes",
                    renderPdfPage = renderPdfPage,
                    onDownloadClick = {
                        val safeTitle = (uiState.activeSummary?.title ?: "johnGPT_Study_Notes")
                            .replace(Regex("[^a-zA-Z0-9_\\- ]"), "")
                            .trim()
                            .replace(" ", "_")
                            .ifBlank { "johnGPT_Study_Notes" }
                        savePdfLauncher.launch("$safeTitle.pdf")
                    },
                    onShareClick = {
                        val uri = FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.fileprovider",
                            pdfFile
                        )
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "application/pdf"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(shareIntent, "Share Study Notes PDF"))
                    }
                )
            }

            // Live / Saved Markdown Summary View
            if (uiState.streamingMarkdown.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = uiState.activeSummary?.title ?: "Summary Preview",
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier.weight(1f)
                            )
                            val activeSum = uiState.activeSummary
                            if (activeSum != null && pdfFile == null && !uiState.isGenerating) {
                                OutlinedButton(onClick = { onConvertToPdfNotes(activeSum) }) {
                                    Icon(
                                        Icons.Outlined.PictureAsPdf,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text("Export PDF")
                                }
                            }
                        }

                        MarkdownMessage(markdown = uiState.streamingMarkdown)

                        val cites = uiState.activeSummary?.parsedCitations().orEmpty()
                        if (cites.isNotEmpty()) {
                            CitationChipsRow(citations = cites, onCitationClick = onCitationClick)
                        }
                    }
                }
            }

            if (savedSummaries.isNotEmpty()) {
                Text("Saved Summaries & Study Notes", style = MaterialTheme.typography.titleMedium)
                savedSummaries.forEach { item ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onOpenSaved(item) }
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.title, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "${item.parsedStyle().label} · ${item.sourceScope}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { onDeleteSummary(item.id) }) {
                                Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete summary")
                            }
                        }
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}

@Composable
private fun GeneratedPdfPreviewCard(
    pdfFile: File,
    totalPages: Int,
    title: String,
    renderPdfPage: suspend (String, Int) -> Bitmap?,
    onDownloadClick: () -> Unit,
    onShareClick: () -> Unit
) {
    var previewPage by remember(pdfFile.absolutePath) { mutableIntStateOf(1) }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var isLoading by remember { mutableStateOf(true) }

    LaunchedEffect(pdfFile.absolutePath, previewPage) {
        isLoading = true
        val prev = bitmap
        val next = renderPdfPage(pdfFile.absolutePath, previewPage - 1)
        bitmap = next
        if (prev != null && prev != next && !prev.isRecycled) prev.recycle()
        isLoading = false
    }

    DisposableEffect(Unit) {
        onDispose { bitmap?.let { if (!it.isRecycled) it.recycle() } }
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "PDF Study Notes Ready",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "$title · $totalPages pages",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(
                        onClick = { if (previewPage > 1) previewPage-- },
                        enabled = previewPage > 1
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = "Previous page")
                    }
                    Text(
                        text = "$previewPage/$totalPages",
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                    IconButton(
                        onClick = { if (previewPage < totalPages) previewPage++ },
                        enabled = previewPage < totalPages
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = "Next page")
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(340.dp),
                contentAlignment = Alignment.Center
            ) {
                if (isLoading) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                } else if (bitmap != null) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Image(
                            bitmap = bitmap!!.asImageBitmap(),
                            contentDescription = "Generated PDF page $previewPage",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onDownloadClick,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("download_pdf_button")
                ) {
                    Icon(Icons.Outlined.Download, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Download PDF")
                }
                OutlinedButton(
                    onClick = onShareClick,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("share_pdf_button")
                ) {
                    Icon(Icons.Outlined.Share, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Share PDF")
                }
            }
        }
    }
}
