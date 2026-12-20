package com.example.data

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.example.phonon.PhononEngineManager
import com.example.phonon.VoiceFileUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

data class InstalledModel(
    val id: String,
    val displayName: String,
    val dir: File,
    val sizeBytes: Long,
    val sampleRate: Int,
    val languages: List<String>,
    val voices: List<String>,
    val isLocalImport: Boolean,
)

data class DownloadProgress(
    val modelId: String,
    val currentFile: String,
    val fileIndex: Int,
    val totalFiles: Int,
    val bytesDownloaded: Long,
    val totalBytes: Long,
) {
    val fraction: Float
        get() = if (totalBytes > 0L) (bytesDownloaded.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
}

class HuggingFaceAuthException(val statusCode: Int, message: String) : IOException(message)

/**
 * Zarządza modelami w `filesDir/models/<model_id>/`, pobieraniem z Hugging Face (z tokenem Bearer
 * i wznawianiem `Range`), katalogiem głosów `gradium/phonon-voices` oraz importem SAF.
 */
class ModelRepository(private val context: Context) {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    val modelsRoot: File
        get() = File(context.filesDir, "models").apply { mkdirs() }

    fun sanitizeId(modelId: String): String =
        modelId.replace("/", "__").replace(Regex("[^a-zA-Z0-9._-]"), "_")

    fun dirForModel(modelId: String): File = File(modelsRoot, sanitizeId(modelId))

    /**
     * Lista modeli jest odczytywana często (każde zapytanie systemowego TTS), a pełny skan
     * kosztuje dysk i CPU: parsowanie config.json i liczenie rozmiaru katalogów. Wynik jest więc
     * trzymany w pamięci i odświeżany, gdy zmieni się odcisk plików (daty i rozmiary).
     */
    fun listInstalledModels(): List<InstalledModel> {
        val key = installedModelsFingerprint()
        installedCache?.let { (cachedKey, models) -> if (cachedKey == key) return models }
        val fresh = scanInstalledModels()
        installedCache = key to fresh
        return fresh
    }

    private fun installedModelsFingerprint(): String = buildString {
        append(modelsRoot.absolutePath)
        val dirs = modelsRoot.listFiles()?.filter { it.isDirectory }?.sortedBy { it.name } ?: return@buildString
        for (dir in dirs) {
            append('|').append(dir.name).append(':').append(dir.lastModified())
            for (name in FINGERPRINT_FILES) {
                val f = File(dir, name)
                append(':').append(f.lastModified()).append('/').append(f.length())
            }
            for (sub in listOf("voices", "embeddings")) append(':').append(File(dir, sub).lastModified())
        }
    }

    private fun scanInstalledModels(): List<InstalledModel> {
        val dirs = modelsRoot.listFiles()?.filter { it.isDirectory } ?: return emptyList()
        return dirs.mapNotNull { dir ->
            if (!PhononEngineManager.isModelComplete(dir)) return@mapNotNull null
            val metaFile = File(dir, ".model_meta.json")
            val (id, displayName, isLocal) = if (metaFile.isFile) {
                runCatching {
                    val obj = JSONObject(metaFile.readText())
                    Triple(
                        obj.optString("id").ifBlank { dir.name },
                        obj.optString("displayName").ifBlank { dir.name },
                        obj.optString("source") == "saf",
                    )
                }.getOrElse { Triple(dir.name, dir.name, false) }
            } else {
                val restoredId = dir.name.replace("__", "/")
                val spec = ModelCatalog.findSpec(restoredId)
                Triple(restoredId, spec?.title ?: restoredId, false)
            }

            val modelMeta = PhononEngineManager.readMetadata(dir)
            val voices = PhononEngineManager.listLocalVoices(dir)
            val sizeBytes = computeDirSize(dir)
            InstalledModel(
                id = id,
                displayName = displayName,
                dir = dir,
                sizeBytes = sizeBytes,
                sampleRate = modelMeta.sampleRate,
                languages = modelMeta.languages,
                voices = voices,
                isLocalImport = isLocal,
            )
        }.sortedWith(
            compareByDescending<InstalledModel> { it.id == ModelCatalog.DEFAULT_MODEL_ID }
                .thenBy { it.displayName.lowercase() },
        )
    }

    fun resolveInstalledModel(preferredModelId: String): InstalledModel? {
        val installed = listInstalledModels()
        return installed.firstOrNull { it.id == preferredModelId }
            ?: installed.firstOrNull()
    }

    suspend fun deleteModel(modelId: String) = withContext(Dispatchers.IO) {
        PhononEngineManager.unloadIfMatches(modelId)
        dirForModel(modelId).deleteRecursively()
        File(modelsRoot, "${sanitizeId(modelId)}.staging").deleteRecursively()
    }

    suspend fun deleteLocalVoice(modelId: String, voiceName: String): Boolean = withContext(Dispatchers.IO) {
        if (voiceName == "default") return@withContext false
        val dir = dirForModel(modelId)
        var removed = false
        listOf("voices", "embeddings").forEach { sub ->
            val f = File(dir, "$sub/$voiceName.safetensors")
            if (f.isFile && f.delete()) removed = true
        }
        removed
    }

    /**
     * Pobiera model z Hugging Face (`config.json`, `tokenizer.json`, `model.q8.gguf`,
     * `default-voice.safetensors`) ze wsparciem wznawiania (`Range`) i nagłówka `Authorization`.
     */
    suspend fun downloadModelFromHuggingFace(
        modelId: String,
        hfToken: String,
        onProgress: (DownloadProgress) -> Unit,
    ): InstalledModel = withContext(Dispatchers.IO) {
        val targetDir = dirForModel(modelId)
        val stagingDir = File(modelsRoot, "${sanitizeId(modelId)}.staging").apply { mkdirs() }
        val files = ModelCatalog.REQUIRED_DOWNLOAD_FILES

        files.forEachIndexed { index, filename ->
            val destFile = File(stagingDir, filename)
            val url = "https://huggingface.co/$modelId/resolve/main/$filename"
            downloadFileWithResume(
                url = url,
                destFile = destFile,
                hfToken = hfToken,
                modelId = modelId,
                displayFile = filename,
                fileIndex = index + 1,
                totalFiles = files.size,
                onProgress = onProgress,
            )
        }

        if (!PhononEngineManager.isModelComplete(stagingDir)) {
            throw IOException("Pobrane pliki modelu są niekompletne.")
        }

        val spec = ModelCatalog.findSpec(modelId)
        writeModelMeta(
            dir = stagingDir,
            id = modelId,
            displayName = spec?.title ?: modelId,
            source = "huggingface",
        )

        PhononEngineManager.unloadIfMatches(modelId)
        targetDir.deleteRecursively()
        if (!stagingDir.renameTo(targetDir)) {
            stagingDir.copyRecursively(targetDir, overwrite = true)
            stagingDir.deleteRecursively()
        }

        listInstalledModels().first { it.id == modelId }
    }

    /**
     * Pobiera i parsuje `voices.jsonl` z `gradium/phonon-voices`.
     */
    suspend fun fetchVoiceCatalog(hfToken: String): Pair<String, List<CatalogVoiceEntry>> =
        withContext(Dispatchers.IO) {
            val requestBuilder = Request.Builder().url(ModelCatalog.VOICE_CATALOG_URL)
            if (hfToken.isNotBlank()) {
                requestBuilder.header("Authorization", "Bearer $hfToken")
            }
            httpClient.newCall(requestBuilder.build()).execute().use { response ->
                if (response.code == 401 || response.code == 403) {
                    throw HuggingFaceAuthException(
                        response.code,
                        "Katalog gradium/phonon-voices wymaga tokena Hugging Face (hf_...) i akceptacji licencji na stronie repozytorium (HTTP ${response.code}).",
                    )
                }
                if (!response.isSuccessful) {
                    throw IOException("Błąd pobierania katalogu głosów: HTTP ${response.code}")
                }
                val raw = response.body?.string().orEmpty()
                raw to parseVoicesJsonl(raw)
            }
        }

    fun parseVoicesJsonl(raw: String): List<CatalogVoiceEntry> {
        if (raw.isBlank()) return emptyList()
        val list = mutableListOf<CatalogVoiceEntry>()
        raw.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return@forEach
            runCatching {
                val obj = JSONObject(trimmed)
                val name = obj.optString("name").trim()
                val filename = obj.optString("filename").trim()
                if (name.isNotEmpty() && filename.isNotEmpty() && !filename.contains("..")) {
                    list += CatalogVoiceEntry(
                        name = name,
                        filename = filename,
                        voiceId = obj.optString("voice_id").takeIf { it.isNotBlank() },
                        language = obj.optString("language").takeIf { it.isNotBlank() },
                        locale = obj.optString("locale").takeIf { it.isNotBlank() },
                        description = obj.optString("description").takeIf { it.isNotBlank() },
                    )
                }
            }
        }
        return list
    }

    /**
     * Pobiera pojedynczy plik głosu `.safetensors` z `gradium/phonon-voices` do `<modelDir>/voices/`
     * i rejestruje go w pamięci jeśli model jest aktualnie załadowany.
     */
    suspend fun downloadVoiceToModel(
        modelId: String,
        entry: CatalogVoiceEntry,
        hfToken: String,
        onProgress: (DownloadProgress) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val modelDir = dirForModel(modelId)
        val voicesDir = File(modelDir, "voices").apply { mkdirs() }
        val safeName = entry.name.replace(Regex("[/\\\\:*?\"<>|]"), "_").trim()
        val destFile = File(voicesDir, "$safeName.safetensors")
        val cleanPath = entry.filename.trimStart('/')
        val url = "https://huggingface.co/${ModelCatalog.VOICE_CATALOG_REPO}/resolve/main/$cleanPath"

        downloadFileWithResume(
            url = url,
            destFile = destFile,
            hfToken = hfToken,
            modelId = modelId,
            displayFile = "${entry.name}.safetensors",
            fileIndex = 1,
            totalFiles = 1,
            onProgress = onProgress,
        )

        PhononEngineManager.registerVoiceIfLoaded(modelId, safeName, destFile)
        destFile
    }

    /**
     * Importuje pojedynczy plik głosu `.safetensors` (np. z Gradium Studio) do `voices/` aktywnego
     * modelu. Plik jest kopiowany do pliku tymczasowego, sprawdzany i bezpiecznie podmieniany
     * z kopią zapasową starego głosu, jeśli silnik odrzuci nowy plik. Zwraca nazwę nowego głosu.
     */
    suspend fun importVoiceFile(modelId: String, uri: Uri): String = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val displayName = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        val name = VoiceFileUtils.sanitizeName(displayName ?: uri.lastPathSegment)
            ?: throw IOException("Nieprawidłowa nazwa pliku głosu (nazwa „default” jest zarezerwowana).")
        val voicesDir = File(dirForModel(modelId), "voices").apply { mkdirs() }
        val dest = File(voicesDir, "$name.safetensors")
        val part = File(voicesDir, "$name.safetensors.part")
        val backup = File(voicesDir, "$name.safetensors.bak")
        var hadBackup = false
        try {
            val input = resolver.openInputStream(uri) ?: throw IOException("Nie można odczytać wybranego pliku.")
            input.use { src ->
                part.outputStream().use { dst ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = src.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > VoiceFileUtils.MAX_VOICE_FILE_BYTES) {
                            throw IOException("Plik jest za duży na głos (limit 64 MB).")
                        }
                        dst.write(buffer, 0, n)
                    }
                }
            }
            val valid = part.inputStream().use { VoiceFileUtils.looksLikeSafetensors(it, part.length()) }
            if (!valid) throw IOException("To nie wygląda na plik głosu .safetensors.")
            if (backup.exists()) backup.delete()
            if (dest.exists()) {
                if (!dest.renameTo(backup)) throw IOException("Nie można przygotować zastąpienia istniejącego głosu „$name”.")
                hadBackup = true
            }
            if (!part.renameTo(dest)) {
                if (hadBackup) backup.renameTo(dest)
                throw IOException("Nie udało się zapisać głosu „$name”.")
            }
            try {
                PhononEngineManager.registerVoiceIfLoaded(modelId, name, dest)
            } catch (t: Throwable) {
                dest.delete()
                if (hadBackup) backup.renameTo(dest)
                throw t
            }
            if (hadBackup && backup.exists()) backup.delete()
        } finally {
            if (part.exists()) part.delete()
            if (hadBackup && !dest.exists() && backup.exists()) {
                backup.renameTo(dest)
            } else if (backup.exists() && dest.exists()) {
                backup.delete()
            }
        }
        name
    }

    /**
     * Importuje lokalny folder checkpointu wybrany przez `ActivityResultContracts.OpenDocumentTree()`
     * do wewnętrznej pamięci aplikacji (`filesDir/models/<model_id>/`), aby usługa systemowa TTS
     * miała do niego stały dostęp bez utraty uprawnień URI.
     */
    suspend fun importFromTreeUri(
        treeUri: Uri,
        onProgress: (String) -> Unit,
    ): InstalledModel = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val folderDisplay = queryFolderName(resolver, treeUri, rootDocId)
            ?.takeIf { it.isNotBlank() }
            ?: "local-model"
        val modelId = "local/${sanitizeId(folderDisplay)}"
        val stagingDir = File(modelsRoot, "${sanitizeId(modelId)}.staging").apply {
            deleteRecursively()
            mkdirs()
        }

        try {
            val rootChildren = listChildren(resolver, treeUri, rootDocId)
            val wantedTopFiles = setOf(
                "config.json",
                "tokenizer.json",
                "model.q8.gguf",
                "model.safetensors",
                "default-voice.safetensors",
            )
            val voiceDirs = setOf("voices", "embeddings")

            for ((name, entry) in rootChildren) {
                val (docId, isDir) = entry
                val quantized = name.removeSuffix(".safetensors") + ".q8.gguf"
                when {
                    !isDir && name in wantedTopFiles && !(name.endsWith(".safetensors") && quantized in rootChildren) -> {
                        copyDocumentFile(resolver, treeUri, docId, File(stagingDir, name), onProgress)
                    }
                    isDir && name in voiceDirs -> {
                        for ((childName, childEntry) in listChildren(resolver, treeUri, docId)) {
                            if (!childEntry.second &&
                                childName.endsWith(".safetensors", ignoreCase = true) &&
                                '/' !in childName
                            ) {
                                copyDocumentFile(
                                    resolver,
                                    treeUri,
                                    childEntry.first,
                                    File(stagingDir, "$name/$childName"),
                                    onProgress,
                                )
                            }
                        }
                    }
                }
            }

            if (!PhononEngineManager.isModelComplete(stagingDir)) {
                throw IOException(
                    "Wybrany folder nie zawiera kompletnego modelu (wymagane: config.json, tokenizer.json oraz model.q8.gguf lub model.safetensors).",
                )
            }

            writeModelMeta(
                dir = stagingDir,
                id = modelId,
                displayName = "$folderDisplay (lokalny)",
                source = "saf",
            )

            val targetDir = dirForModel(modelId)
            PhononEngineManager.unloadIfMatches(modelId)
            targetDir.deleteRecursively()
            if (!stagingDir.renameTo(targetDir)) {
                stagingDir.copyRecursively(targetDir, overwrite = true)
                stagingDir.deleteRecursively()
            }

            listInstalledModels().first { it.id == modelId }
        } finally {
            stagingDir.deleteRecursively()
        }
    }

    private fun downloadFileWithResume(
        url: String,
        destFile: File,
        hfToken: String,
        modelId: String,
        displayFile: String,
        fileIndex: Int,
        totalFiles: Int,
        onProgress: (DownloadProgress) -> Unit,
    ) {
        if (destFile.isFile && destFile.length() > 0L) {
            onProgress(
                DownloadProgress(
                    modelId = modelId,
                    currentFile = displayFile,
                    fileIndex = fileIndex,
                    totalFiles = totalFiles,
                    bytesDownloaded = destFile.length(),
                    totalBytes = destFile.length(),
                ),
            )
            return
        }

        val partFile = File(destFile.parentFile, "${destFile.name}.part")
        val existingBytes = if (partFile.isFile) partFile.length() else 0L

        val reqBuilder = Request.Builder().url(url)
        if (hfToken.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer $hfToken")
        }
        if (existingBytes > 0L) {
            reqBuilder.header("Range", "bytes=$existingBytes-")
        }

        httpClient.newCall(reqBuilder.build()).execute().use { response ->
            when (response.code) {
                401, 403 -> throw HuggingFaceAuthException(
                    response.code,
                    "Odmowa dostępu (HTTP ${response.code}) dla $modelId. Wpisz poprawny token HF i zaakceptuj licencję CC BY-NC 4.0 na stronie modelu.",
                )
                404 -> throw IOException("Nie znaleziono pliku $displayFile w repozytorium $modelId (HTTP 404).")
                416 -> {
                    // Plik .part ma już pełny rozmiar lub serwer odrzucił zakres — usuń i pobierz od zera
                    partFile.delete()
                    downloadFileWithResume(
                        url, destFile, hfToken, modelId, displayFile, fileIndex, totalFiles, onProgress,
                    )
                    return
                }
            }

            if (!response.isSuccessful) {
                throw IOException("Błąd pobierania $displayFile: HTTP ${response.code}")
            }

            val body = response.body ?: throw IOException("Pusta odpowiedź dla $displayFile")
            val isAppend = response.code == 206 && existingBytes > 0L
            val contentLen = body.contentLength()
            val expectedTotal = when {
                isAppend && contentLen > 0L -> existingBytes + contentLen
                contentLen > 0L -> contentLen
                else -> -1L
            }

            if (!isAppend && partFile.exists()) {
                partFile.delete()
            }

            var downloaded = if (isAppend) existingBytes else 0L
            onProgress(
                DownloadProgress(
                    modelId = modelId,
                    currentFile = displayFile,
                    fileIndex = fileIndex,
                    totalFiles = totalFiles,
                    bytesDownloaded = downloaded,
                    totalBytes = expectedTotal,
                ),
            )

            body.byteStream().use { input ->
                FileOutputStream(partFile, isAppend).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var lastEmit = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 100L || (expectedTotal > 0L && downloaded >= expectedTotal)) {
                            lastEmit = now
                            onProgress(
                                DownloadProgress(
                                    modelId = modelId,
                                    currentFile = displayFile,
                                    fileIndex = fileIndex,
                                    totalFiles = totalFiles,
                                    bytesDownloaded = downloaded,
                                    totalBytes = expectedTotal,
                                ),
                            )
                        }
                    }
                    output.flush()
                }
            }

            if (expectedTotal > 0L && partFile.length() != expectedTotal) {
                throw IOException(
                    "Niepełne pobranie $displayFile (${partFile.length()} / $expectedTotal B). Spróbuj ponownie, aby wznowić.",
                )
            }

            if (destFile.exists()) destFile.delete()
            if (!partFile.renameTo(destFile)) {
                partFile.copyTo(destFile, overwrite = true)
                partFile.delete()
            }
        }
    }

    private fun listChildren(
        resolver: ContentResolver,
        treeUri: Uri,
        parentDocId: String,
    ): Map<String, Pair<String, Boolean>> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
        )
        val result = mutableMapOf<String, Pair<String, Boolean>>()
        resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)
                val name = cursor.getString(1) ?: continue
                val mime = cursor.getString(2)
                result[name] = id to (mime == Document.MIME_TYPE_DIR)
            }
        }
        return result
    }

    private fun queryFolderName(resolver: ContentResolver, treeUri: Uri, docId: String): String? {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        return runCatching {
            resolver.query(docUri, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    private fun copyDocumentFile(
        resolver: ContentResolver,
        treeUri: Uri,
        docId: String,
        target: File,
        onProgress: (String) -> Unit,
    ) {
        onProgress(target.name)
        target.parentFile?.mkdirs()
        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        val input = resolver.openInputStream(uri)
            ?: throw IOException("Nie można odczytać pliku ${target.name}")
        input.use { src ->
            target.outputStream().use { dst ->
                src.copyTo(dst, 256 * 1024)
            }
        }
    }

    private fun writeModelMeta(dir: File, id: String, displayName: String, source: String) {
        val obj = JSONObject().apply {
            put("id", id)
            put("displayName", displayName)
            put("source", source)
        }
        File(dir, ".model_meta.json").writeText(obj.toString())
    }

    private companion object {
        val FINGERPRINT_FILES = listOf(
            "config.json", "tokenizer.json", ".model_meta.json",
            "model.q8.gguf", "model.safetensors", "default-voice.safetensors",
        )

        @Volatile
        var installedCache: Pair<String, List<InstalledModel>>? = null
    }

    private fun computeDirSize(dir: File): Long {
        var total = 0L
        dir.walkTopDown().forEach { if (it.isFile && !it.name.endsWith(".part")) total += it.length() }
        return total
    }
}
