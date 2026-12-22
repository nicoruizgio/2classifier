package com.screen.classifier.classifier

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.InputStream

data class StoredModelFile(
    val name: String,
    val file: File,
    val sizeBytes: Long,
)

data class ModelStorageSnapshot(
    val modelsDirectoryPath: String,
    val onnxModel: StoredModelFile? = null,
    val tokenizer: StoredModelFile? = null,
    val config: StoredModelFile? = null,
) {
    val isComplete: Boolean
        get() = onnxModel != null && tokenizer != null
}

/**
 * Manages ONNX model, SentencePiece tokenizer, and optional config files stored locally
 * outside the APK in the app's models directory.
 */
class LocalModelStore(
    private val modelsDirectory: File,
) {
    private val _snapshot = MutableStateFlow(scanDirectory())
    val snapshot: StateFlow<ModelStorageSnapshot> = _snapshot.asStateFlow()

    val modelsDirectoryPath: String
        get() = modelsDirectory.absolutePath

    fun refresh(): ModelStorageSnapshot {
        val current = scanDirectory()
        _snapshot.value = current
        return current
    }

    fun importOnnxModel(context: Context, uri: Uri): StoredModelFile {
        val displayName = resolveDisplayName(context, uri) ?: DEFAULT_ONNX_NAME
        val safeName = sanitizeFileName(displayName, requiredExtension = ".onnx", fallback = DEFAULT_ONNX_NAME)
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Could not open selected ONNX file.")
        return input.use { stream ->
            importStream(stream, safeName, replaceExtension = ".onnx")
        }
    }

    fun importTokenizer(context: Context, uri: Uri): StoredModelFile {
        val displayName = resolveDisplayName(context, uri) ?: DEFAULT_TOKENIZER_NAME
        val safeName = sanitizeFileName(displayName, requiredExtension = ".model", fallback = DEFAULT_TOKENIZER_NAME)
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Could not open selected tokenizer file.")
        return input.use { stream ->
            importStream(stream, safeName, replaceExtension = ".model")
        }
    }

    fun importConfig(context: Context, uri: Uri): StoredModelFile {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Could not open selected config file.")
        return input.use { stream ->
            importStream(stream, DEFAULT_CONFIG_NAME, replaceExtension = ".json")
        }
    }

    internal fun importStream(
        input: InputStream,
        targetFileName: String,
        replaceExtension: String,
    ): StoredModelFile {
        ensureDirectory()
        val tempFile = File(modelsDirectory, "$targetFileName.tmp")
        val targetFile = File(modelsDirectory, targetFileName)

        try {
            tempFile.outputStream().use { out ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                }
                out.flush()
            }

            // Remove any previous artifact with the same extension so only one active file exists.
            modelsDirectory.listFiles()?.forEach { existing ->
                if (existing.isFile &&
                    existing.name != tempFile.name &&
                    existing.name.endsWith(replaceExtension, ignoreCase = true)
                ) {
                    existing.delete()
                }
            }

            if (targetFile.exists()) {
                targetFile.delete()
            }
            check(tempFile.renameTo(targetFile)) {
                "Failed to finalize imported file ${targetFile.name}"
            }
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        }

        refresh()
        return StoredModelFile(
            name = targetFile.name,
            file = targetFile,
            sizeBytes = targetFile.length(),
        )
    }

    fun clearAll() {
        modelsDirectory.listFiles()?.forEach { file ->
            if (file.isFile) {
                file.delete()
            }
        }
        refresh()
    }

    private fun ensureDirectory() {
        if (!modelsDirectory.exists()) {
            modelsDirectory.mkdirs()
        }
    }

    private fun scanDirectory(): ModelStorageSnapshot {
        val files = modelsDirectory.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") }
            ?: emptyList()

        val onnx = files
            .filter { it.name.endsWith(".onnx", ignoreCase = true) }
            .maxByOrNull { it.lastModified() }
            ?.toStoredModelFile()

        val tokenizer = files
            .filter {
                it.name.equals(DEFAULT_TOKENIZER_NAME, ignoreCase = true) ||
                    it.name.endsWith(".model", ignoreCase = true)
            }
            .sortedByDescending { it.name.equals(DEFAULT_TOKENIZER_NAME, ignoreCase = true) }
            .firstOrNull()
            ?.toStoredModelFile()

        val config = files
            .firstOrNull { it.name.equals(DEFAULT_CONFIG_NAME, ignoreCase = true) }
            ?.toStoredModelFile()

        return ModelStorageSnapshot(
            modelsDirectoryPath = modelsDirectory.absolutePath,
            onnxModel = onnx,
            tokenizer = tokenizer,
            config = config,
        )
    }

    private fun File.toStoredModelFile() = StoredModelFile(
        name = name,
        file = this,
        sizeBytes = length(),
    )

    companion object {
        const val DEFAULT_ONNX_NAME = "model_quantized.onnx"
        const val DEFAULT_TOKENIZER_NAME = "spm.model"
        const val DEFAULT_CONFIG_NAME = "model_config.json"
        private const val COPY_BUFFER_BYTES = 64 * 1024

        fun defaultDirectory(context: Context): File =
            context.getExternalFilesDir("models") ?: File(context.filesDir, "models")

        private fun resolveDisplayName(context: Context, uri: Uri): String? {
            return runCatching {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else {
                        null
                    }
                }
            }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
        }

        internal fun sanitizeFileName(
            rawName: String,
            requiredExtension: String,
            fallback: String,
        ): String {
            val base = rawName
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .trim('_')
            if (base.isEmpty()) return fallback
            return if (base.endsWith(requiredExtension, ignoreCase = true)) {
                base
            } else {
                "$base$requiredExtension"
            }
        }
    }
}
