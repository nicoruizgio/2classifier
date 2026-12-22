package com.screen.classifier.inspector

import android.content.Context
import com.screen.classifier.accessibility.AccessibilitySnapshotSerializer
import com.screen.classifier.accessibility.AccessibilityTreeSnapshot
import com.screen.classifier.accessibility.PackageFilter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

data class InspectorDumpFile(
    val name: String,
    val file: File,
    val sizeBytes: Long,
    val lastModifiedMillis: Long,
)

class InspectorDumpStore(
    val dumpsDir: File,
) {
    private val lock = Any()
    private val _dumps = MutableStateFlow(scanDumpsLocked())
    val dumps: StateFlow<List<InspectorDumpFile>> = _dumps.asStateFlow()

    val dumpsDirectoryPath: String
        get() = dumpsDir.absolutePath

    fun refresh(): List<InspectorDumpFile> = synchronized(lock) {
        val current = scanDumpsLocked()
        _dumps.value = current
        current
    }

    fun saveSnapshot(snapshot: AccessibilityTreeSnapshot): InspectorDumpFile? {
        if (!PackageFilter.shouldInspectNodeHierarchy(snapshot.packageName)) {
            return null
        }

        val serializedJson = AccessibilitySnapshotSerializer.toJson(snapshot)

        return synchronized(lock) {
            if (!dumpsDir.exists()) {
                dumpsDir.mkdirs()
            }

            val targetFile = createUniqueDumpFileLocked(snapshot.capturedAtMillis)
            targetFile.writeText(serializedJson, Charsets.UTF_8)
            targetFile.setLastModified(snapshot.capturedAtMillis)

            val saved = InspectorDumpFile(
                name = targetFile.name,
                file = targetFile,
                sizeBytes = targetFile.length(),
                lastModifiedMillis = targetFile.lastModified(),
            )
            _dumps.value = scanDumpsLocked()
            saved
        }
    }

    fun deleteDump(fileName: String): Boolean = synchronized(lock) {
        val target = resolveSafeFile(fileName) ?: return@synchronized false
        val deleted = target.exists() && target.delete()
        _dumps.value = scanDumpsLocked()
        deleted
    }

    fun clearAllDumps(): Int = synchronized(lock) {
        var deletedCount = 0
        val files = dumpsDir.listFiles { file -> file.isFile && file.name.endsWith(".json") }
        files?.forEach { file ->
            if (file.delete()) {
                deletedCount++
            }
        }
        _dumps.value = scanDumpsLocked()
        deletedCount
    }

    fun readDumpPreview(fileName: String, maxChars: Int = 16_384): String? = synchronized(lock) {
        val target = resolveSafeFile(fileName) ?: return@synchronized null
        if (!target.exists() || !target.isFile) return@synchronized null

        target.bufferedReader(Charsets.UTF_8).use { reader ->
            val buffer = CharArray(maxChars)
            val read = reader.read(buffer, 0, maxChars)
            if (read <= 0) return@synchronized ""
            val hasMore = reader.read() != -1
            val content = String(buffer, 0, read)
            if (hasMore) "$content\n… (truncated preview)" else content
        }
    }

    private fun resolveSafeFile(fileName: String): File? {
        if (fileName.isBlank() ||
            fileName.contains('/') ||
            fileName.contains('\\') ||
            fileName.contains("..") ||
            !fileName.endsWith(".json")
        ) {
            return null
        }
        return File(dumpsDir, fileName)
    }

    private fun createUniqueDumpFileLocked(capturedAtMillis: Long): File {
        val timestamp = FILE_TIMESTAMP_FORMATTER.format(Instant.ofEpochMilli(capturedAtMillis))
        val baseName = "ig_dump_$timestamp"
        var candidate = File(dumpsDir, "$baseName.json")
        var suffix = 1
        while (candidate.exists()) {
            candidate = File(dumpsDir, "${baseName}_$suffix.json")
            suffix++
        }
        return candidate
    }

    private fun scanDumpsLocked(): List<InspectorDumpFile> {
        if (!dumpsDir.exists() || !dumpsDir.isDirectory) return emptyList()
        val files = dumpsDir.listFiles { file -> file.isFile && file.name.endsWith(".json") }
            ?: return emptyList()

        return files
            .map { file ->
                InspectorDumpFile(
                    name = file.name,
                    file = file,
                    sizeBytes = file.length(),
                    lastModifiedMillis = file.lastModified(),
                )
            }
            .sortedWith(
                compareByDescending<InspectorDumpFile> { it.lastModifiedMillis }
                    .thenByDescending { it.name },
            )
    }

    companion object {
        const val DUMPS_SUBDIR: String = "inspector_dumps"

        private val FILE_TIMESTAMP_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS", Locale.US)
                .withZone(ZoneOffset.UTC)

        fun defaultDirectory(context: Context): File {
            val externalDir = context.getExternalFilesDir(DUMPS_SUBDIR)
            return externalDir ?: File(context.filesDir, DUMPS_SUBDIR)
        }
    }
}
