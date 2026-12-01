package com.example.model

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.data.local.ChatRepository
import com.example.data.local.LocalModelEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

enum class DownloadStatus {
    IDLE,
    DOWNLOADING,
    EXTRACTING,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class DownloadProgress(
    val modelId: String,
    val status: DownloadStatus,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val errorMessage: String? = null
) {
    val progressFraction: Float
        get() = if (totalBytes > 0L) (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

class ModelDownloadManager(
    private val context: Context,
    private val repository: ChatRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = mutableMapOf<String, Job>()

    private val client = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private val _downloads = MutableStateFlow<Map<String, DownloadProgress>>(emptyMap())
    val downloads: StateFlow<Map<String, DownloadProgress>> = _downloads.asStateFlow()

    val modelsDir: File
        get() = File(context.filesDir, "models").apply { mkdirs() }

    val sttModelsDir: File
        get() = File(context.filesDir, "stt_models").apply { mkdirs() }

    fun downloadCatalogModel(
        model: CatalogModel,
        bearerToken: String? = null,
        onReady: (LocalModelEntity) -> Unit = {}
    ) {
        startDownload(
            id = model.id,
            name = model.name,
            family = model.family,
            type = model.type,
            quantization = model.quantization,
            url = model.downloadUrl,
            fileName = model.fileName,
            expectedBytes = model.approxSizeBytes,
            isCustom = false,
            bearerToken = bearerToken,
            onReady = onReady
        )
    }

    fun downloadCustomModelLink(
        name: String,
        url: String,
        type: ModelType,
        bearerToken: String? = null,
        onReady: (LocalModelEntity) -> Unit = {}
    ) {
        val trimmedUrl = url.trim()
        val parsedFileName = trimmedUrl
            .substringBefore("?")
            .substringAfterLast("/")
            .ifBlank { if (type == ModelType.STT) "custom_stt.zip" else "custom_model.task" }
        val cleanName = name.trim().ifBlank {
            parsedFileName.substringBeforeLast(".").take(36)
        }
        val id = "custom_${UUID.nameUUIDFromBytes(trimmedUrl.toByteArray()).toString().take(8)}"

        startDownload(
            id = id,
            name = cleanName,
            family = "Custom Link",
            type = type,
            quantization = if (type == ModelType.STT) "Offline STT" else "Custom",
            url = trimmedUrl,
            fileName = parsedFileName,
            expectedBytes = 0L,
            isCustom = true,
            bearerToken = bearerToken,
            onReady = onReady
        )
    }

    suspend fun importLocalModelFile(
        uri: Uri,
        type: ModelType,
        customName: String? = null
    ): Result<LocalModelEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val displayName = resolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (cursor.moveToFirst() && nameIndex >= 0) cursor.getString(nameIndex) else null
            } ?: "imported_${System.currentTimeMillis()}.task"

            val safeFileName = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val id = "local_${UUID.randomUUID().toString().take(8)}"

            val finalPath: String
            val finalSize: Long

            if (type == ModelType.STT && safeFileName.endsWith(".zip", ignoreCase = true)) {
                val tempZip = File(sttModelsDir, "$id.zip")
                resolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tempZip).use { output -> input.copyTo(output) }
                } ?: error("Cannot read selected archive.")
                val extractDir = File(sttModelsDir, id)
                extractZipSafely(tempZip, extractDir)
                tempZip.delete()
                val resolvedDir = resolveVoskModelRoot(extractDir)
                finalPath = resolvedDir.absolutePath
                finalSize = directorySize(extractDir)
            } else {
                val targetFile = File(modelsDir, "${id}_$safeFileName")
                resolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(targetFile).use { output -> input.copyTo(output) }
                } ?: error("Cannot read selected file.")
                finalPath = targetFile.absolutePath
                finalSize = targetFile.length()
            }

            val entity = LocalModelEntity(
                id = id,
                name = customName?.trim()?.ifBlank { null } ?: safeFileName.substringBeforeLast("."),
                family = "Local File",
                downloadUrl = "local://device-storage",
                localPath = finalPath,
                sizeBytes = finalSize,
                type = type.name,
                quantization = "Imported",
                isReady = true,
                isCustom = true
            )
            repository.upsertLocalModel(entity)
            entity
        }
    }

    fun cancelDownload(modelId: String) {
        activeJobs[modelId]?.cancel()
        activeJobs.remove(modelId)
        updateProgress(
            DownloadProgress(
                modelId = modelId,
                status = DownloadStatus.CANCELLED
            )
        )
    }

    suspend fun deleteDownloadedModel(model: LocalModelEntity) = withContext(Dispatchers.IO) {
        activeJobs[model.id]?.cancel()
        val file = File(model.localPath)
        if (file.exists()) {
            if (file.isDirectory) {
                val sttParent = File(sttModelsDir, model.id)
                if (sttParent.exists()) sttParent.deleteRecursively() else file.deleteRecursively()
            } else {
                file.delete()
            }
        }
        repository.deleteLocalModel(model.id)
        _downloads.update { it - model.id }
    }

    private fun startDownload(
        id: String,
        name: String,
        family: String,
        type: ModelType,
        quantization: String,
        url: String,
        fileName: String,
        expectedBytes: Long,
        isCustom: Boolean,
        bearerToken: String?,
        onReady: (LocalModelEntity) -> Unit
    ) {
        if (!url.startsWith("https://") && !url.startsWith("http://")) {
            updateProgress(
                DownloadProgress(
                    modelId = id,
                    status = DownloadStatus.FAILED,
                    errorMessage = "Please enter a valid http(s):// model link."
                )
            )
            return
        }

        activeJobs[id]?.cancel()
        val job = scope.launch {
            val tempFile = File(
                if (type == ModelType.STT) sttModelsDir else modelsDir,
                "${id}_$fileName.part"
            )
            try {
                updateProgress(
                    DownloadProgress(
                        modelId = id,
                        status = DownloadStatus.DOWNLOADING,
                        totalBytes = expectedBytes
                    )
                )

                val resolvedUrl = resolveDirectDownloadUrl(url, bearerToken)
                val requestBuilder = Request.Builder().url(resolvedUrl)
                if (!bearerToken.isNullOrBlank()) {
                    requestBuilder.header("Authorization", "Bearer ${bearerToken.trim()}")
                }

                client.newCall(requestBuilder.build()).execute().use { response ->
                    if (!response.isSuccessful) {
                        val hint = if (response.code == 401 || response.code == 403) {
                            "Access denied (HTTP ${response.code}). If this is a gated model like Gemma, add your Hugging Face token."
                        } else {
                            "Download failed (HTTP ${response.code}). Check link and connection."
                        }
                        throw IllegalStateException(hint)
                    }

                    val body = response.body ?: throw IllegalStateException("Empty response body.")
                    val contentLength = body.contentLength().takeIf { it > 0L } ?: expectedBytes

                    var downloaded = 0L
                    var lastReportTime = System.currentTimeMillis()
                    var lastReportBytes = 0L

                    body.byteStream().use { input ->
                        FileOutputStream(tempFile).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                downloaded += read

                                val now = System.currentTimeMillis()
                                if (now - lastReportTime >= 250L) {
                                    val elapsedSec = ((now - lastReportTime) / 1000.0).coerceAtLeast(0.1)
                                    val speed = ((downloaded - lastReportBytes) / elapsedSec).toLong()
                                    lastReportTime = now
                                    lastReportBytes = downloaded
                                    updateProgress(
                                        DownloadProgress(
                                            modelId = id,
                                            status = DownloadStatus.DOWNLOADING,
                                            bytesDownloaded = downloaded,
                                            totalBytes = contentLength,
                                            speedBytesPerSec = speed
                                        )
                                    )
                                }
                            }
                            output.flush()
                        }
                    }
                }

                val finalPath: String
                val finalSize: Long

                if (type == ModelType.STT && (fileName.endsWith(".zip", ignoreCase = true) || resolvedUrl.contains(".zip", ignoreCase = true))) {
                    updateProgress(
                        DownloadProgress(
                            modelId = id,
                            status = DownloadStatus.EXTRACTING,
                            bytesDownloaded = tempFile.length(),
                            totalBytes = tempFile.length()
                        )
                    )
                    val extractRoot = File(sttModelsDir, id)
                    if (extractRoot.exists()) extractRoot.deleteRecursively()
                    extractZipSafely(tempFile, extractRoot)
                    tempFile.delete()
                    val modelRoot = resolveVoskModelRoot(extractRoot)
                    if (!File(modelRoot, "conf").exists() && !File(modelRoot, "am").exists()) {
                        throw IllegalStateException("Archive does not contain a valid Vosk acoustic model (missing am/conf).")
                    }
                    finalPath = modelRoot.absolutePath
                    finalSize = directorySize(extractRoot)
                } else {
                    val destFile = File(modelsDir, "${id}_$fileName")
                    if (destFile.exists()) destFile.delete()
                    if (!tempFile.renameTo(destFile)) {
                        tempFile.copyTo(destFile, overwrite = true)
                        tempFile.delete()
                    }
                    finalPath = destFile.absolutePath
                    finalSize = destFile.length()
                }

                val entity = LocalModelEntity(
                    id = id,
                    name = name,
                    family = family,
                    downloadUrl = resolvedUrl,
                    localPath = finalPath,
                    sizeBytes = finalSize,
                    type = type.name,
                    quantization = quantization,
                    isReady = true,
                    isCustom = isCustom
                )
                repository.upsertLocalModel(entity)

                updateProgress(
                    DownloadProgress(
                        modelId = id,
                        status = DownloadStatus.COMPLETED,
                        bytesDownloaded = finalSize,
                        totalBytes = finalSize
                    )
                )
                onReady(entity)
            } catch (e: CancellationException) {
                tempFile.delete()
                updateProgress(DownloadProgress(modelId = id, status = DownloadStatus.CANCELLED))
            } catch (e: Exception) {
                tempFile.delete()
                updateProgress(
                    DownloadProgress(
                        modelId = id,
                        status = DownloadStatus.FAILED,
                        errorMessage = e.message ?: "Download error"
                    )
                )
            } finally {
                activeJobs.remove(id)
            }
        }
        activeJobs[id] = job
    }

    private fun resolveDirectDownloadUrl(rawUrl: String, bearerToken: String?): String {
        if (!rawUrl.startsWith("https://api.github.com/repos/")) {
            return rawUrl
        }
        val reqBuilder = Request.Builder()
            .url(rawUrl)
            .header("Accept", "application/vnd.github+json")
        if (!bearerToken.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer ${bearerToken.trim()}")
        }
        client.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                return rawUrl.replace("https://api.github.com/repos/", "https://github.com/")
                    .replace("/releases/tags/", "/archive/refs/tags/") + ".zip"
            }
            val json = JSONObject(resp.body?.string().orEmpty())
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val assetUrl = asset.optString("browser_download_url", "")
                    if (assetUrl.endsWith(".zip", ignoreCase = true)) {
                        return assetUrl
                    }
                }
            }
            val zipBall = json.optString("zipball_url", "")
            if (zipBall.isNotBlank()) return zipBall
        }
        return rawUrl
    }

    private fun extractZipSafely(zipFile: File, targetDir: File) {
        targetDir.mkdirs()
        val canonicalTarget = targetDir.canonicalPath + File.separator
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile), 64 * 1024)).use { zis ->
            val buffer = ByteArray(64 * 1024)
            var entry = zis.nextEntry
            while (entry != null) {
                val outFile = File(targetDir, entry.name)
                if (!outFile.canonicalPath.startsWith(canonicalTarget)) {
                    throw SecurityException("Blocked unsafe zip entry: ${entry.name}")
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos ->
                        var count: Int
                        while (zis.read(buffer).also { count = it } != -1) {
                            fos.write(buffer, 0, count)
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private fun resolveVoskModelRoot(extractDir: File): File {
        extractDir.walkTopDown()
            .maxDepth(4)
            .filter { it.isDirectory }
            .firstOrNull { dir ->
                File(dir, "am").isDirectory && File(dir, "conf").isDirectory
            }?.let { return it }

        extractDir.walkTopDown()
            .maxDepth(4)
            .filter { it.isDirectory }
            .firstOrNull { dir ->
                File(dir, "conf").isDirectory || File(dir, "am").isDirectory
            }?.let { return it }

        return extractDir
    }

    private fun directorySize(dir: File): Long {
        if (!dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun updateProgress(progress: DownloadProgress) {
        _downloads.update { current -> current + (progress.modelId to progress) }
    }
}
