package com.screen.classifier.export

import com.screen.classifier.data.GroundTruthImportEntry
import com.screen.classifier.evaluation.EvaluationCsvParser
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

data class ParsedSessionLabelCsv(
    val entries: List<GroundTruthImportEntry>,
    val skippedBlankCount: Int,
)

sealed interface SessionLabelCsvParseResult {
    data class Success(val parsed: ParsedSessionLabelCsv) : SessionLabelCsvParseResult
    data class Failure(
        val message: String,
        val details: List<String> = emptyList(),
    ) : SessionLabelCsvParseResult {
        fun formattedMessage(): String =
            if (details.isEmpty()) {
                message
            } else {
                buildString {
                    append(message)
                    details.take(5).forEach { detail ->
                        append("\n• ")
                        append(detail)
                    }
                    if (details.size > 5) {
                        append("\n• ...and ${details.size - 5} more error(s).")
                    }
                }
            }
    }
}

/**
 * Parses an externally labeled Session CSV (typically exported by [SessionCsvExporter])
 * matching rows by stable `unit_id` and reading `ground_truth_labels` (or fallback `labels`).
 *
 * Supported label values:
 * - `0`, `false`, `none`, `negative`, `not_political`, `not-political` -> explicit negative (`emptyList()`)
 * - `1`, `true` -> `[defaultBinaryLabel]` (default `"political"`)
 * - Single or semicolon-separated label names (e.g. `political`, `political;economy`)
 * - Blank cell: skipped by default so partial external annotation leaves unlabeled rows untouched
 *   (or treated as explicit negative when [treatBlankAsNegative] is true).
 */
object SessionLabelCsvImporter {

    private const val UTF8_BOM = '\uFEFF'
    private val INTEGER_REGEX = Regex("""^-?\d+$""")
    private val NEGATIVE_TOKENS = setOf(
        "0",
        "false",
        "none",
        "negative",
        "not_political",
        "not-political",
        "not political",
    )

    fun parse(
        inputStream: InputStream,
        defaultBinaryLabel: String = EvaluationCsvParser.DEFAULT_BINARY_LABEL,
        treatBlankAsNegative: Boolean = false,
    ): SessionLabelCsvParseResult {
        val bytes = try {
            inputStream.readBytes()
        } catch (t: Throwable) {
            return SessionLabelCsvParseResult.Failure(
                "Could not read CSV file: ${t.message ?: t.javaClass.simpleName}",
            )
        }

        val content = try {
            val decoder = StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            return SessionLabelCsvParseResult.Failure(
                "File is not valid UTF-8 text. Please export your CSV using UTF-8 encoding.",
            )
        }

        return parse(
            content = content,
            defaultBinaryLabel = defaultBinaryLabel,
            treatBlankAsNegative = treatBlankAsNegative,
        )
    }

    fun parse(
        content: String,
        defaultBinaryLabel: String = EvaluationCsvParser.DEFAULT_BINARY_LABEL,
        treatBlankAsNegative: Boolean = false,
    ): SessionLabelCsvParseResult {
        val normalizedBinaryLabel = defaultBinaryLabel.trim()
            .ifEmpty { EvaluationCsvParser.DEFAULT_BINARY_LABEL }
        val sanitized = content.removePrefix(UTF8_BOM.toString())
        if (sanitized.isBlank()) {
            return SessionLabelCsvParseResult.Failure("CSV file is empty.")
        }

        val rows = when (val tokenized = tokenizeCsv(sanitized)) {
            is TokenizeResult.Error -> return SessionLabelCsvParseResult.Failure(tokenized.message)
            is TokenizeResult.Success -> tokenized.rows
        }
        if (rows.isEmpty()) {
            return SessionLabelCsvParseResult.Failure("CSV file is empty.")
        }

        val headerFields = rows.first().fields
        val normalizedHeaders = headerFields.map { it.trim().lowercase() }

        val unitIdIndices = normalizedHeaders.indices.filter { normalizedHeaders[it] == "unit_id" }
        val gtIndices = normalizedHeaders.indices.filter { normalizedHeaders[it] == "ground_truth_labels" }
        val fallbackLabelIndices = normalizedHeaders.indices.filter { normalizedHeaders[it] == "labels" }

        val labelIndices = if (gtIndices.isNotEmpty()) gtIndices else fallbackLabelIndices

        val missing = buildList {
            if (unitIdIndices.isEmpty()) add("unit_id")
            if (labelIndices.isEmpty()) add("ground_truth_labels")
        }
        if (missing.isNotEmpty()) {
            val found = headerFields.map { it.trim() }.filter { it.isNotEmpty() }
            val foundSummary = if (found.isEmpty()) "(none)" else found.joinToString(", ")
            return SessionLabelCsvParseResult.Failure(
                "Missing required CSV column(s): ${missing.joinToString(", ")}. Found columns: $foundSummary.",
            )
        }
        if (unitIdIndices.size > 1) {
            return SessionLabelCsvParseResult.Failure("CSV header contains duplicate 'unit_id' columns.")
        }
        if (labelIndices.size > 1) {
            return SessionLabelCsvParseResult.Failure("CSV header contains duplicate label columns.")
        }

        val unitIdIndex = unitIdIndices.single()
        val labelIndex = labelIndices.single()
        val requiredCols = maxOf(unitIdIndex, labelIndex) + 1

        val entriesByUnitId = LinkedHashMap<Long, GroundTruthImportEntry>()
        val rowErrors = ArrayList<String>()
        var skippedBlankCount = 0

        for (row in rows.drop(1)) {
            if (row.fields.all { it.isBlank() }) continue

            if (row.fields.size < requiredCols) {
                rowErrors.add(
                    "Row ${row.lineNumber}: expected at least $requiredCols column(s), found ${row.fields.size}.",
                )
                continue
            }

            val rawUnitId = row.fields[unitIdIndex].trim()
            val unitId = rawUnitId.toLongOrNull()
            if (unitId == null || unitId <= 0L) {
                rowErrors.add("Row ${row.lineNumber}: invalid unit_id '$rawUnitId'.")
                continue
            }

            val rawLabelCell = row.fields[labelIndex].trim()
            if (rawLabelCell.isEmpty()) {
                if (treatBlankAsNegative) {
                    entriesByUnitId[unitId] = GroundTruthImportEntry(unitId = unitId, labels = emptyList())
                } else {
                    skippedBlankCount++
                }
                continue
            }

            when (val parsedCell = parseLabelCell(rawLabelCell, normalizedBinaryLabel, row.lineNumber)) {
                is CellResult.Error -> rowErrors.add(parsedCell.message)
                is CellResult.Success -> {
                    entriesByUnitId[unitId] = GroundTruthImportEntry(
                        unitId = unitId,
                        labels = parsedCell.labels,
                    )
                }
            }
        }

        if (rowErrors.isNotEmpty()) {
            return SessionLabelCsvParseResult.Failure(
                message = "CSV import validation failed with ${rowErrors.size} error(s):",
                details = rowErrors,
            )
        }

        if (entriesByUnitId.isEmpty() && skippedBlankCount == 0) {
            return SessionLabelCsvParseResult.Failure("CSV file contains a header row but no data rows.")
        }

        return SessionLabelCsvParseResult.Success(
            ParsedSessionLabelCsv(
                entries = entriesByUnitId.values.toList(),
                skippedBlankCount = skippedBlankCount,
            ),
        )
    }

    private sealed interface CellResult {
        data class Success(val labels: List<String>) : CellResult
        data class Error(val message: String) : CellResult
    }

    private fun parseLabelCell(
        trimmed: String,
        defaultBinaryLabel: String,
        lineNumber: Int,
    ): CellResult {
        val lower = trimmed.lowercase()
        if (!trimmed.contains(';')) {
            return when {
                lower in NEGATIVE_TOKENS -> CellResult.Success(emptyList())
                trimmed == "1" || lower == "true" -> CellResult.Success(listOf(defaultBinaryLabel))
                INTEGER_REGEX.matches(trimmed) -> CellResult.Error(
                    "Row $lineNumber: invalid numeric label '$trimmed' (use 0/1, true/false, none, or label names).",
                )
                else -> CellResult.Success(listOf(trimmed))
            }
        }

        val segments = trimmed.split(';')
        val parsed = ArrayList<String>(segments.size)
        val seen = HashSet<String>()
        for (segment in segments) {
            val token = segment.trim()
            if (token.isEmpty()) {
                return CellResult.Error(
                    "Row $lineNumber: malformed semicolon-separated labels '$trimmed' (empty segment).",
                )
            }
            val tokenLower = token.lowercase()
            if (tokenLower in NEGATIVE_TOKENS || token == "1" || tokenLower == "true" || INTEGER_REGEX.matches(token)) {
                return CellResult.Error(
                    "Row $lineNumber: invalid token '$token' in multi-label cell '$trimmed'.",
                )
            }
            if (seen.add(tokenLower)) {
                parsed.add(token)
            }
        }
        return CellResult.Success(parsed)
    }

    private data class CsvRow(
        val lineNumber: Int,
        val fields: List<String>,
    )

    private sealed interface TokenizeResult {
        data class Success(val rows: List<CsvRow>) : TokenizeResult
        data class Error(val message: String) : TokenizeResult
    }

    private fun tokenizeCsv(content: String): TokenizeResult {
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
                        if (i + 1 < len && content[i + 1] == '\n') i++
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
                        rows.add(CsvRow(rowStartLine, currentRow.toList()))
                        currentRow.clear()
                        if (ch == '\r' && i + 1 < len && content[i + 1] == '\n') i++
                        lineNumber++
                        rowStartLine = lineNumber
                        fieldStart = true
                        quoteJustClosed = false
                        i++
                        continue
                    }
                    ' ', '\t' -> {
                        i++
                        continue
                    }
                    else -> return TokenizeResult.Error(
                        "Malformed CSV at line $lineNumber: unexpected character '$ch' after closing quote.",
                    )
                }
            }

            when (ch) {
                '"' -> {
                    if (fieldStart) {
                        inQuotes = true
                        fieldStart = false
                    } else {
                        return TokenizeResult.Error(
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
                    rows.add(CsvRow(rowStartLine, currentRow.toList()))
                    currentRow.clear()
                    if (ch == '\r' && i + 1 < len && content[i + 1] == '\n') i++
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
            return TokenizeResult.Error(
                "Malformed CSV starting at line $rowStartLine: unclosed quoted field.",
            )
        }
        if (currentRow.isNotEmpty() || currentField.isNotEmpty() || quoteJustClosed) {
            currentRow.add(currentField.toString())
            rows.add(CsvRow(rowStartLine, currentRow.toList()))
        }
        return TokenizeResult.Success(rows)
    }
}
