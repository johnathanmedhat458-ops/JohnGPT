package com.example.data.pdf

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

private const val TAG = "GoogleDriveImporter"

data class DriveRemoteFile(
    val fileId: String,
    val fileName: String,
    val sourceUrl: String,
    val exportMimeType: String? = null
)

sealed interface DriveImportResult {
    data class Success(val downloadedFiles: List<DownloadedDrivePdf>) : DriveImportResult
    data class Error(val message: String) : DriveImportResult
}

data class DownloadedDrivePdf(
    val fileId: String,
    val fileName: String,
    val localFile: File,
    val sourceUrl: String
)

class GoogleDriveImporter {
    private val client = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun extractFolderId(url: String): String? {
        val folderRegex = Regex("drive\\.google\\.com/(?:drive/(?:u/\\d+/)?folders/|folderview\\?id=)([a-zA-Z0-9_-]+)")
        return folderRegex.find(url)?.groupValues?.getOrNull(1)
    }

    fun extractFileId(url: String): String? {
        val patterns = listOf(
            Regex("drive\\.google\\.com/file/d/([a-zA-Z0-9_-]+)"),
            Regex("drive\\.google\\.com/open\\?id=([a-zA-Z0-9_-]+)"),
            Regex("drive\\.google\\.com/uc\\?.*id=([a-zA-Z0-9_-]+)")
        )
        for (pattern in patterns) {
            val match = pattern.find(url)?.groupValues?.getOrNull(1)
            if (!match.isNullOrBlank()) return match
        }
        return null
    }

    suspend fun listFolderPdfs(
        folderUrl: String,
        accessToken: String? = null
    ): Result<List<DriveRemoteFile>> = withContext(Dispatchers.IO) {
        try {
            val folderId = extractFolderId(folderUrl)
            if (folderId == null) {
                val singleId = extractFileId(folderUrl)
                if (singleId != null) {
                    if (!accessToken.isNullOrBlank()) {
                        val meta = fetchSingleFileMetaViaApi(singleId, accessToken)
                        if (meta != null) {
                            return@withContext Result.success(listOf(meta))
                        }
                    }
                    return@withContext Result.success(
                        listOf(
                            DriveRemoteFile(
                                fileId = singleId,
                                fileName = "drive_document_$singleId.pdf",
                                sourceUrl = folderUrl
                            )
                        )
                    )
                }
                return@withContext Result.failure(
                    IllegalArgumentException("Invalid Google Drive folder or PDF link.")
                )
            }

            if (!accessToken.isNullOrBlank()) {
                val apiResult = listFolderViaDriveApi(folderId, accessToken)
                if (apiResult.isSuccess) {
                    val apiFiles = apiResult.getOrThrow()
                    if (apiFiles.isNotEmpty()) {
                        return@withContext Result.success(apiFiles)
                    }
                } else {
                    Log.w(TAG, "Drive API listing failed: ${apiResult.exceptionOrNull()?.message}")
                }
            }

            val embeddedUrl = "https://drive.google.com/embeddedfolderview?id=$folderId#list"
            val html = fetchHtml(embeddedUrl)
            val found = parseEmbeddedFolderHtml(html).toMutableList()

            if (found.isEmpty()) {
                val standardHtml = fetchHtml("https://drive.google.com/drive/folders/$folderId")
                found.addAll(parseStandardFolderHtml(standardHtml))
            }

            val deduped = found.distinctBy { it.fileId }
            if (deduped.isEmpty()) {
                val hint = if (accessToken.isNullOrBlank()) {
                    "This Google Drive folder requires Drive access permission or 'Anyone with the link' sharing. Tap 'Import Drive' to grant Google Drive permission, or use Device Picker."
                } else {
                    "No PDF files were found inside this Google Drive folder."
                }
                Result.failure(IllegalStateException(hint))
            } else {
                Result.success(deduped)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed listing Drive folder", e)
            Result.failure(e)
        }
    }

    private fun listFolderViaDriveApi(
        folderId: String,
        accessToken: String
    ): Result<List<DriveRemoteFile>> {
        val collected = mutableListOf<DriveRemoteFile>()
        val subfolderIds = mutableListOf<String>()

        fetchFolderChildrenViaApi(folderId, accessToken, collected, subfolderIds)
            .onFailure { return Result.failure(it) }

        if (collected.isEmpty() && subfolderIds.isNotEmpty()) {
            for (subId in subfolderIds.take(6)) {
                fetchFolderChildrenViaApi(subId, accessToken, collected, mutableListOf())
                if (collected.size >= 6) break
            }
        }

        return Result.success(collected.distinctBy { it.fileId })
    }

    private fun fetchFolderChildrenViaApi(
        folderId: String,
        accessToken: String,
        collectedPdfs: MutableList<DriveRemoteFile>,
        subfolderIds: MutableList<String>
    ): Result<Unit> {
        val q = URLEncoder.encode("'$folderId' in parents and trashed = false", "UTF-8")
        val fields = URLEncoder.encode(
            "files(id,name,mimeType,size,shortcutDetails(targetId,targetMimeType))",
            "UTF-8"
        )
        val url = "https://www.googleapis.com/drive/v3/files?q=$q&fields=$fields&orderBy=name" +
            "&supportsAllDrives=true&includeItemsFromAllDrives=true&pageSize=100"

        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .build()

        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                return Result.failure(
                    IllegalStateException("Drive API HTTP ${response.code}: ${body.take(240)}")
                )
            }
            val json = JSONObject(body)
            val files = json.optJSONArray("files") ?: return Result.success(Unit)
            for (i in 0 until files.length()) {
                val item = files.optJSONObject(i) ?: continue
                val id = item.optString("id")
                val name = item.optString("name", "document.pdf")
                val mime = item.optString("mimeType")

                when {
                    mime == "application/vnd.google-apps.folder" -> {
                        if (id.isNotBlank()) subfolderIds.add(id)
                    }
                    mime == "application/vnd.google-apps.shortcut" -> {
                        val shortcut = item.optJSONObject("shortcutDetails")
                        val targetId = shortcut?.optString("targetId").orEmpty()
                        val targetMime = shortcut?.optString("targetMimeType").orEmpty()
                        if (targetId.isNotBlank() && (targetMime == "application/pdf" || name.endsWith(".pdf", true))) {
                            collectedPdfs.add(
                                DriveRemoteFile(
                                    fileId = targetId,
                                    fileName = ensurePdfExt(name),
                                    sourceUrl = "https://drive.google.com/file/d/$targetId/view"
                                )
                            )
                        }
                    }
                    mime == "application/pdf" || name.endsWith(".pdf", ignoreCase = true) -> {
                        collectedPdfs.add(
                            DriveRemoteFile(
                                fileId = id,
                                fileName = ensurePdfExt(name),
                                sourceUrl = "https://drive.google.com/file/d/$id/view"
                            )
                        )
                    }
                    mime == "application/vnd.google-apps.document" ||
                        mime == "application/vnd.google-apps.presentation" -> {
                        collectedPdfs.add(
                            DriveRemoteFile(
                                fileId = id,
                                fileName = ensurePdfExt(name),
                                sourceUrl = "https://drive.google.com/file/d/$id/view",
                                exportMimeType = "application/pdf"
                            )
                        )
                    }
                }
            }
            return Result.success(Unit)
        }
    }

    private fun fetchSingleFileMetaViaApi(fileId: String, accessToken: String): DriveRemoteFile? {
        val fields = URLEncoder.encode("id,name,mimeType,shortcutDetails(targetId,targetMimeType)", "UTF-8")
        val url = "https://www.googleapis.com/drive/v3/files/$fileId?fields=$fields&supportsAllDrives=true"
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val json = JSONObject(response.body?.string().orEmpty())
                val name = json.optString("name", "document.pdf")
                val mime = json.optString("mimeType")
                val exportMime = if (mime == "application/vnd.google-apps.document" ||
                    mime == "application/vnd.google-apps.presentation"
                ) "application/pdf" else null
                DriveRemoteFile(
                    fileId = fileId,
                    fileName = ensurePdfExt(name),
                    sourceUrl = "https://drive.google.com/file/d/$fileId/view",
                    exportMimeType = exportMime
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun downloadPdf(
        remoteFile: DriveRemoteFile,
        destFile: File,
        accessToken: String? = null
    ): Result<DownloadedDrivePdf> = withContext(Dispatchers.IO) {
        try {
            var resolvedName = remoteFile.fileName
            var downloaded = false

            if (!accessToken.isNullOrBlank()) {
                val apiDownloadUrl = if (remoteFile.exportMimeType != null) {
                    "https://www.googleapis.com/drive/v3/files/${remoteFile.fileId}/export?mimeType=application/pdf"
                } else {
                    "https://www.googleapis.com/drive/v3/files/${remoteFile.fileId}?alt=media&supportsAllDrives=true"
                }
                downloaded = attemptDownload(
                    url = apiDownloadUrl,
                    destFile = destFile,
                    accessToken = accessToken
                ) { headerName ->
                    if (!headerName.isNullOrBlank()) resolvedName = headerName
                }
            }

            if (!downloaded) {
                val primaryUrl = "https://drive.google.com/uc?export=download&id=${remoteFile.fileId}"
                downloaded = attemptDownload(primaryUrl, destFile, null) { headerName ->
                    if (!headerName.isNullOrBlank()) resolvedName = headerName
                }

                if (!downloaded) {
                    val html = fetchHtml(primaryUrl)
                    val confirmUrl = extractConfirmDownloadUrl(html, remoteFile.fileId)
                        ?: "https://drive.usercontent.google.com/download?id=${remoteFile.fileId}&export=download&confirm=t"
                    downloaded = attemptDownload(confirmUrl, destFile, null) { headerName ->
                        if (!headerName.isNullOrBlank()) resolvedName = headerName
                    }
                }
            }

            if (!downloaded || !hasPdfHeader(destFile)) {
                destFile.delete()
                return@withContext Result.failure(
                    IllegalStateException(
                        "Could not download ${remoteFile.fileName}. Ensure Google Drive access is granted or upload via Device Picker."
                    )
                )
            }

            Result.success(
                DownloadedDrivePdf(
                    fileId = remoteFile.fileId,
                    fileName = ensurePdfExt(resolvedName),
                    localFile = destFile,
                    sourceUrl = remoteFile.sourceUrl
                )
            )
        } catch (e: Exception) {
            destFile.delete()
            Log.e(TAG, "Failed downloading ${remoteFile.fileId}", e)
            Result.failure(e)
        }
    }

    private fun ensurePdfExt(name: String): String =
        if (name.endsWith(".pdf", ignoreCase = true)) name else "$name.pdf"

    private fun fetchHtml(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
            .build()
        client.newCall(request).execute().use { response ->
            return response.body?.string().orEmpty()
        }
    }

    private fun attemptDownload(
        url: String,
        destFile: File,
        accessToken: String?,
        onHeaderFileName: (String?) -> Unit
    ): Boolean {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
        if (!accessToken.isNullOrBlank()) {
            builder.header("Authorization", "Bearer $accessToken")
        }
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) return false
            val disposition = response.header("Content-Disposition")
            val parsedName = disposition?.let {
                Regex("filename\\*?=(?:UTF-8'')?\"?([^\";]+)\"?").find(it)?.groupValues?.getOrNull(1)
            }
            onHeaderFileName(parsedName)

            val contentType = response.header("Content-Type").orEmpty()
            if (contentType.contains("text/html", ignoreCase = true)) {
                return false
            }

            val body = response.body ?: return false
            destFile.parentFile?.mkdirs()
            body.byteStream().use { input ->
                FileOutputStream(destFile).use { output ->
                    input.copyTo(output)
                }
            }
            return hasPdfHeader(destFile)
        }
    }

    private fun hasPdfHeader(file: File): Boolean {
        if (!file.exists() || file.length() < 5) return false
        return file.inputStream().use { input ->
            val buf = ByteArray(5)
            input.read(buf) == 5 && String(buf, Charsets.US_ASCII) == "%PDF-"
        }
    }

    private fun parseEmbeddedFolderHtml(html: String): List<DriveRemoteFile> {
        val results = mutableListOf<DriveRemoteFile>()
        val entryRegex = Regex(
            """href="https://drive\.google\.com/file/d/([a-zA-Z0-9_-]+)/view[^"]*"[^>]*>.*?<div class="flip-entry-title">([^<]+)</div>""",
            setOf(RegexOption.DOT_MATCHES_ALL)
        )
        for (match in entryRegex.findAll(html)) {
            val id = match.groupValues[1]
            val title = decodeHtmlEntities(match.groupValues[2].trim())
            if (title.endsWith(".pdf", ignoreCase = true) || !title.contains('.')) {
                results.add(
                    DriveRemoteFile(
                        fileId = id,
                        fileName = ensurePdfExt(title),
                        sourceUrl = "https://drive.google.com/file/d/$id/view"
                    )
                )
            }
        }
        return results
    }

    private fun parseStandardFolderHtml(html: String): List<DriveRemoteFile> {
        val results = mutableListOf<DriveRemoteFile>()
        val regex = Regex("""\["([a-zA-Z0-9_-]{20,60})",\s*\[[^\]]*\],\s*"([^"]+\.pdf)"""", RegexOption.IGNORE_CASE)
        for (match in regex.findAll(html)) {
            val id = match.groupValues[1]
            val name = decodeHtmlEntities(match.groupValues[2].trim())
            results.add(
                DriveRemoteFile(
                    fileId = id,
                    fileName = name,
                    sourceUrl = "https://drive.google.com/file/d/$id/view"
                )
            )
        }
        if (results.isEmpty()) {
            val linkRegex = Regex("""https://drive\.google\.com/file/d/([a-zA-Z0-9_-]{20,60})/""")
            for ((index, match) in linkRegex.findAll(html).withIndex()) {
                val id = match.groupValues[1]
                results.add(
                    DriveRemoteFile(
                        fileId = id,
                        fileName = "Course_Source_${index + 1}.pdf",
                        sourceUrl = "https://drive.google.com/file/d/$id/view"
                    )
                )
            }
        }
        return results
    }

    private fun extractConfirmDownloadUrl(html: String, fileId: String): String? {
        val uuidMatch = Regex("""name="uuid"\s+value="([^"]+)"""").find(html)?.groupValues?.getOrNull(1)
        val confirmMatch = Regex("""name="confirm"\s+value="([^"]+)"""").find(html)?.groupValues?.getOrNull(1)
        if (!uuidMatch.isNullOrBlank()) {
            val confirm = confirmMatch ?: "t"
            return "https://drive.usercontent.google.com/download?id=$fileId&export=download&confirm=$confirm&uuid=$uuidMatch"
        }
        val hrefMatch = Regex("""href="(/uc\?export=download[^"]+)"""").find(html)?.groupValues?.getOrNull(1)
        return hrefMatch?.let { "https://drive.google.com${decodeHtmlEntities(it)}" }
    }

    private fun decodeHtmlEntities(input: String): String = input
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
}
