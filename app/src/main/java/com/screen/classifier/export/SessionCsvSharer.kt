package com.screen.classifier.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

object SessionCsvSharer {

    private const val EXPORT_CACHE_DIR = "csv_exports"

    fun writeToUri(context: Context, uri: Uri, csvContent: String) {
        val output = context.contentResolver.openOutputStream(uri)
            ?: throw IllegalStateException("Could not open destination file for writing.")
        output.use { stream ->
            stream.write(csvContent.toByteArray(Charsets.UTF_8))
            stream.flush()
        }
    }

    fun shareCsv(context: Context, fileName: String, csvContent: String) {
        val exportDir = File(context.cacheDir, EXPORT_CACHE_DIR).apply { mkdirs() }
        val targetFile = File(exportDir, fileName)
        targetFile.writeText(csvContent, Charsets.UTF_8)

        val authority = "${context.packageName}.fileprovider"
        val uri = FileProvider.getUriForFile(context, authority, targetFile)

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, fileName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        val chooser = Intent.createChooser(shareIntent, "Share $fileName").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }
}
