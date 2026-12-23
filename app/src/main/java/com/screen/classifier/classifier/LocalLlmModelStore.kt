package com.screen.classifier.classifier

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.InputStream

data class LocalLlmStorageSnapshot(
    val modelsDirectoryPath: String,
    val ggufModel: StoredModelFile? = null,
) {
    val isConfigured: Boolean
        get() = ggufModel != null
}

/**
 * Manages a local GGUF model file stored outside the APK in the app's local LLM models directory.
 * Supports offline SAF stream import, atomic replacement of any previous `.gguf` artifact, and deletion.
 */
class LocalLlmModelStore(
    private val modelsDirectory: File,
) {
    private val _snapshot = MutableStateFlow(scanDirectory())
    val snapshot: StateFlow<LocalLlmStorageSnapshot> = _snapshot.asStateFlow()

    val modelsDirectoryPath: String
        get() = modelsDirectory.absolutePath

    fun refresh(): LocalLlmStorageSnapshot {
        val current = scanDirectory()
        _snapshot.value = current
        return current
    }

    fun importGgufModel(context: Context, uri: Uri): StoredModelFile {
        val displayName = resolveDisplayName(context, uri) ?: DEFAULT_GGUF_NAME
        val safeName = sanitizeFileName(
            rawName = displayName,
            requiredExtension = GGUF_EXTENSION,
            fallback = DEFAULT_GGUF_NAME,
        )
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Could not open selected GGUF model file.")
        return input.use { stream ->
            importStream(stream, safeName)
        }
    }

    internal fun importStream(
        input: InputStream,
        targetFileName: String,
    ): StoredModelFile {
        val safeName = sanitizeFileName(
            rawName = targetFileName,
            requiredExtension = GGUF_EXTENSION,
            fallback = DEFAULT_GGUF_NAME,
        )
        ensureDirectory()
        val tempFile = File(modelsDirectory, "$safeName.tmp")
        val targetFile = File(modelsDirectory, safeName)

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

            // Remove any previous .gguf artifact so only one active local LLM model exists.
            modelsDirectory.listFiles()?.forEach { existing ->
                if (existing.isFile &&
                    existing.name != tempFile.name &&
                    existing.name.endsWith(GGUF_EXTENSION, ignoreCase = true)
                ) {
                    existing.delete()
                }
            }

            if (targetFile.exists()) {
                targetFile.delete()
            }
            check(tempFile.renameTo(targetFile)) {
                "Failed to finalize imported GGUF file ${targetFile.name}"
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

    private fun scanDirectory(): LocalLlmStorageSnapshot {
        val files = modelsDirectory.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") }
            ?: emptyList()

        val gguf = files
            .filter { it.name.endsWith(GGUF_EXTENSION, ignoreCase = true) }
            .maxByOrNull { it.lastModified() }
            ?.let { file ->
                StoredModelFile(
                    name = file.name,
                    file = file,
                    sizeBytes = file.length(),
                )
            }

        return LocalLlmStorageSnapshot(
            modelsDirectoryPath = modelsDirectory.absolutePath,
            ggufModel = gguf,
        )
    }

    companion object {
        const val GGUF_EXTENSION = ".gguf"
        const val DEFAULT_GGUF_NAME = "Qwen3-1.7B-Q4_K_M.gguf"
        private const val COPY_BUFFER_BYTES = 64 * 1024

        fun defaultDirectory(context: Context): File =
            context.getExternalFilesDir("llm_models") ?: File(context.filesDir, "llm_models")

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
            requiredExtension: String = GGUF_EXTENSION,
            fallback: String = DEFAULT_GGUF_NAME,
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
