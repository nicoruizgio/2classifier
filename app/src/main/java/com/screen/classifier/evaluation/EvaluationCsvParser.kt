package com.screen.classifier.evaluation

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

data class ParsedEvaluationUnit(
    val rowIndex: Int,
    val text: String,
    val groundTruthLabels: List<String>,
)

data class ParsedEvaluationDataset(
    val units: List<ParsedEvaluationUnit>,
    val candidateLabels: List<String>,
)

sealed interface EvaluationCsvParseResult {
    data class Success(val dataset: ParsedEvaluationDataset) : EvaluationCsvParseResult
    data class Failure(
        val message: String,
        val details: List<String> = emptyList(),
    ) : EvaluationCsvParseResult {
        fun formattedMessage(): String =
            if (details.isEmpty()) {
                message
            } else {
                buildString {
                    append(message)
                    details.take(MAX_DISPLAYED_DETAILS).forEach { detail ->
                        append("\n• ")
                        append(detail)
                    }
                    if (details.size > MAX_DISPLAYED_DETAILS) {
                        append("\n• ...and ${details.size - MAX_DISPLAYED_DETAILS} more error(s).")
                    }
                }
            }

        companion object {
            private const val MAX_DISPLAYED_DETAILS = 5
        }
    }
}

/**
 * RFC-4180 compliant UTF-8 CSV parser for Evaluation Datasets with `text` and `labels` columns.
 *
 * Supported `labels` encodings:
 * - Binary numeric: `0` (negative) / `1` (positive -> [defaultBinaryLabel])
 * - Binary boolean: `false` (negative) / `true` (positive -> [defaultBinaryLabel]), case-insensitive
 * - Single-label name: empty (negative) / `political` (or any label name)
 * - Multi-label semicolon-separated: e.g. `political;economy`
 */
object EvaluationCsvParser {

    const val DEFAULT_BINARY_LABEL = "political"

    private val INTEGER_REGEX = Regex("""^-?\d+$""")
    private const val UTF8_BOM = '\uFEFF'

    fun parse(
        inputStream: InputStream,
        defaultBinaryLabel: String = DEFAULT_BINARY_LABEL,
    ): EvaluationCsvParseResult {
        val bytes = try {
            inputStream.readBytes()
        } catch (t: Throwable) {
            return EvaluationCsvParseResult.Failure(
                message = "Could not read CSV file: ${t.message ?: t.javaClass.simpleName}",
            )
        }

        val content = try {
            val decoder = StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            return EvaluationCsvParseResult.Failure(
                message = "File is not valid UTF-8 text. Please export your CSV using UTF-8 encoding.",
            )
        }

        return parse(content = content, defaultBinaryLabel = defaultBinaryLabel)
    }

    fun parse(
        content: String,
        defaultBinaryLabel: String = DEFAULT_BINARY_LABEL,
    ): EvaluationCsvParseResult {
        val normalizedBinaryLabel = defaultBinaryLabel.trim().ifEmpty { DEFAULT_BINARY_LABEL }
        val sanitized = content.removePrefix(UTF8_BOM.toString())
        if (sanitized.isBlank()) {
            return EvaluationCsvParseResult.Failure("CSV file is empty.")
        }

        val parsedRows = when (val tokenResult = tokenizeCsv(sanitized)) {
            is CsvTokenizeResult.Error -> return EvaluationCsvParseResult.Failure(tokenResult.message)
            is CsvTokenizeResult.Success -> tokenResult.rows
        }

        if (parsedRows.isEmpty()) {
            return EvaluationCsvParseResult.Failure("CSV file is empty.")
        }

        val headerRow = parsedRows.first()
        val normalizedHeaders = headerRow.fields.map { it.trim().lowercase() }

        val textIndices = normalizedHeaders.indices.filter { normalizedHeaders[it] == "text" }
        val labelIndices = normalizedHeaders.indices.filter { normalizedHeaders[it] == "labels" }

        val missingColumns = buildList {
            if (textIndices.isEmpty()) add("text")
            if (labelIndices.isEmpty()) add("labels")
        }
        if (missingColumns.isNotEmpty()) {
            val found = headerRow.fields.map { it.trim() }.filter { it.isNotEmpty() }
            val foundSummary = if (found.isEmpty()) "(none)" else found.joinToString(", ")
            return EvaluationCsvParseResult.Failure(
                message = "Missing required CSV column(s): ${missingColumns.joinToString(", ")}. Found columns: $foundSummary.",
            )
        }
        if (textIndices.size > 1) {
            return EvaluationCsvParseResult.Failure("CSV header contains duplicate 'text' columns.")
        }
        if (labelIndices.size > 1) {
            return EvaluationCsvParseResult.Failure("CSV header contains duplicate 'labels' columns.")
        }

        val textColumnIndex = textIndices.single()
        val labelsColumnIndex = labelIndices.single()
        val requiredColumnCount = maxOf(textColumnIndex, labelsColumnIndex) + 1

        val units = ArrayList<ParsedEvaluationUnit>()
        val rowErrors = ArrayList<String>()
        val candidateLabelMap = LinkedHashMap<String, String>() // lowercase -> canonical label

        for (row in parsedRows.drop(1)) {
            if (row.fields.all { it.isBlank() }) {
                continue
            }

            if (row.fields.size < requiredColumnCount) {
                rowErrors.add(
                    "Row ${row.lineNumber}: expected at least $requiredColumnCount column(s) to read 'text' and 'labels', found ${row.fields.size}.",
                )
                continue
            }

            val rawText = row.fields[textColumnIndex]
            val cleanedText = rawText.replace("\r\n", "\n").replace('\r', '\n').trim()
            if (cleanedText.isEmpty()) {
                rowErrors.add("Row ${row.lineNumber}: 'text' column is empty.")
                continue
            }

            val rawLabels = row.fields[labelsColumnIndex]
            when (val labelResult = parseLabelsCell(rawLabels, normalizedBinaryLabel, row.lineNumber)) {
                is LabelCellResult.Error -> {
                    rowErrors.add(labelResult.message)
                }
                is LabelCellResult.Success -> {
                    val canonicalLabels = labelResult.labels.map { label ->
                        val key = label.lowercase()
                        candidateLabelMap.getOrPut(key) { label }
                    }.distinct()
                    units.add(
                        ParsedEvaluationUnit(
                            rowIndex = units.size,
                            text = cleanedText,
                            groundTruthLabels = canonicalLabels,
                        ),
                    )
                }
            }
        }

        if (rowErrors.isNotEmpty()) {
            return EvaluationCsvParseResult.Failure(
                message = "CSV validation failed with ${rowErrors.size} error(s):",
                details = rowErrors,
            )
        }

        if (units.isEmpty()) {
            return EvaluationCsvParseResult.Failure("CSV file contains a header row but no data rows.")
        }

        val candidateLabels = if (candidateLabelMap.isEmpty()) {
            listOf(normalizedBinaryLabel)
        } else {
            candidateLabelMap.values.toList()
        }

        return EvaluationCsvParseResult.Success(
            ParsedEvaluationDataset(
                units = units,
                candidateLabels = candidateLabels,
            ),
        )
    }

    private sealed interface LabelCellResult {
        data class Success(val labels: List<String>) : LabelCellResult
        data class Error(val message: String) : LabelCellResult
    }

    private fun parseLabelsCell(
        rawCell: String,
        defaultBinaryLabel: String,
        lineNumber: Int,
    ): LabelCellResult {
        val trimmed = rawCell.trim()
        if (trimmed.isEmpty()) {
            return LabelCellResult.Success(emptyList())
        }

        // Single-value binary encodings.
        if (!trimmed.contains(';')) {
            return when {
                trimmed == "0" || trimmed.equals("false", ignoreCase = true) ->
                    LabelCellResult.Success(emptyList())
                trimmed == "1" || trimmed.equals("true", ignoreCase = true) ->
                    LabelCellResult.Success(listOf(defaultBinaryLabel))
                INTEGER_REGEX.matches(trimmed) ->
                    LabelCellResult.Error(
                        "Row $lineNumber: invalid numeric label '$trimmed' (expected 0/1, true/false, or label names).",
                    )
                else ->
                    LabelCellResult.Success(listOf(trimmed))
            }
        }

        // Multi-label semicolon-separated names.
        val rawSegments = trimmed.split(';')
        val parsedLabels = ArrayList<String>(rawSegments.size)
        val seenLowercase = HashSet<String>()

        for (segment in rawSegments) {
            val token = segment.trim()
            if (token.isEmpty()) {
                return LabelCellResult.Error(
                    "Row $lineNumber: malformed semicolon-separated labels '$trimmed' (contains empty label segment).",
                )
            }
            if (
                token == "0" ||
                token == "1" ||
                token.equals("true", ignoreCase = true) ||
                token.equals("false", ignoreCase = true) ||
                INTEGER_REGEX.matches(token)
            ) {
                return LabelCellResult.Error(
                    "Row $lineNumber: invalid token '$token' in multi-label cell '$trimmed'. Use label names separated by ';'.",
                )
            }
            if (seenLowercase.add(token.lowercase())) {
                parsedLabels.add(token)
            }
        }

        return LabelCellResult.Success(parsedLabels)
    }

    private data class CsvRow(
        val lineNumber: Int,
        val fields: List<String>,
    )

    private sealed interface CsvTokenizeResult {
        data class Success(val rows: List<CsvRow>) : CsvTokenizeResult
        data class Error(val message: String) : CsvTokenizeResult
    }

    private fun tokenizeCsv(content: String): CsvTokenizeResult {
        val rows = ArrayList<CsvRow>()
        val currentRow = ArrayList<String>()
        val currentField = StringBuilder()

        var inQuotes = false
        var fieldStart = true
        var quoteJustClosed = false
        var lineNumber = 1
        var rowStartLine = 1
        var i = 0
        val len = content.length

        while (i < len) {
            val ch = content[i]

            if (inQuotes) {
                when (ch) {
                    '"' -> {
                        if (i + 1 < len && content[i + 1] == '"') {
                            currentField.append('"')
                            i += 2
                            continue
                        } else {
                            inQuotes = false
                            quoteJustClosed = true
                        }
                    }
                    '\r' -> {
                        currentField.append('\n')
                        if (i + 1 < len && content[i + 1] == '\n') {
                            i++
                        }
                        lineNumber++
                    }
                    '\n' -> {
                        currentField.append('\n')
                        lineNumber++
                    }
                    else -> currentField.append(ch)
                }
                i++
                continue
            }

            if (quoteJustClosed) {
                when (ch) {
                    ',' -> {
                        currentRow.add(currentField.toString())
                        currentField.setLength(0)
                        fieldStart = true
                        quoteJustClosed = false
                        i++
                        continue
                    }
                    '\r', '\n' -> {
                        currentRow.add(currentField.toString())
                        currentField.setLength(0)
                        rows.add(CsvRow(lineNumber = rowStartLine, fields = currentRow.toList()))
                        currentRow.clear()
                        if (ch == '\r' && i + 1 < len && content[i + 1] == '\n') {
                            i++
                        }
                        lineNumber++
                        rowStartLine = lineNumber
                        fieldStart = true
                        quoteJustClosed = false
                        i++
                        continue
                    }
                    ' ', '\t' -> {
                        // Allow trailing whitespace after closing quote before delimiter/newline.
                        i++
                        continue
                    }
                    else -> {
                        return CsvTokenizeResult.Error(
                            "Malformed CSV at line $lineNumber: unexpected character '$ch' after closing quote.",
                        )
                    }
                }
            }

            when (ch) {
                '"' -> {
                    if (fieldStart) {
                        inQuotes = true
                        fieldStart = false
                    } else {
                        return CsvTokenizeResult.Error(
                            "Malformed CSV at line $lineNumber: unescaped quote inside unquoted field.",
                        )
                    }
                }
                ',' -> {
                    currentRow.add(currentField.toString())
                    currentField.setLength(0)
                    fieldStart = true
                }
                '\r', '\n' -> {
                    currentRow.add(currentField.toString())
                    currentField.setLength(0)
                    rows.add(CsvRow(lineNumber = rowStartLine, fields = currentRow.toList()))
                    currentRow.clear()
                    if (ch == '\r' && i + 1 < len && content[i + 1] == '\n') {
                        i++
                    }
                    lineNumber++
                    rowStartLine = lineNumber
                    fieldStart = true
                }
                else -> {
                    currentField.append(ch)
                    fieldStart = false
                }
            }
            i++
        }

        if (inQuotes) {
            return CsvTokenizeResult.Error(
                "Malformed CSV starting at line $rowStartLine: unclosed quoted field.",
            )
        }

        if (currentRow.isNotEmpty() || currentField.isNotEmpty() || quoteJustClosed) {
            currentRow.add(currentField.toString())
            rows.add(CsvRow(lineNumber = rowStartLine, fields = currentRow.toList()))
        }

        return CsvTokenizeResult.Success(rows)
    }
}
