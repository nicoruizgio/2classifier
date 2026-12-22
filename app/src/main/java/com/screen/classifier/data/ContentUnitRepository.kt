package com.screen.classifier.data

import com.screen.classifier.data.local.ContentUnitDao
import com.screen.classifier.data.local.ContentUnitEntity
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.ContentUnit
import com.screen.classifier.domain.ParsedContentUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Persists captured Instagram Content Units in Room with strict per-Session deduplication
 * and in-place updating when a truncated caption is expanded during the same Session.
 */
class ContentUnitRepository(
    private val contentUnitDao: ContentUnitDao,
) {
    private val writeMutex = Mutex()

    fun observeContentUnitsForSession(sessionId: Long): Flow<List<ContentUnit>> =
        contentUnitDao.observeBySessionId(sessionId).map { entities ->
            entities.map { it.toDomain() }
        }

    suspend fun getContentUnitsForSession(sessionId: Long): List<ContentUnit> =
        contentUnitDao.getBySessionId(sessionId).map { it.toDomain() }

    suspend fun getAllContentUnits(): List<ContentUnit> =
        contentUnitDao.getAll().map { it.toDomain() }

    /**
     * Records [units] into [sessionId], deduplicating against existing Content Units in the
     * same Session and updating truncated captions in place when an expanded version arrives.
     *
     * Returns the number of newly inserted or updated rows.
     */
    suspend fun recordContentUnits(
        sessionId: Long,
        units: List<ParsedContentUnit>,
        capturedAtMillis: Long,
    ): Int {
        if (units.isEmpty()) return 0

        return writeMutex.withLock {
            val existing = contentUnitDao.getBySessionId(sessionId)
                .map { it.toDomain() }
                .toMutableList()
            var mutations = 0

            for (rawUnit in units) {
                val normalizedText = normalizeText(rawUnit.text)
                if (normalizedText.isBlank()) continue

                val normalizedAuthor = normalizeAuthor(rawUnit.authorHandle)
                val incomingTruncated = rawUnit.isTruncated || isTruncatedCaption(normalizedText)
                val incomingPrefix = if (incomingTruncated) {
                    stripTruncationSuffix(normalizedText)
                } else {
                    normalizedText
                }

                // 1. Exact duplicate check within the same Session.
                val exactMatchIndex = existing.indexOfFirst { current ->
                    typesCompatibleForDedup(current.contentType, rawUnit.contentType) &&
                        authorsCompatible(current.authorHandle, normalizedAuthor) &&
                        normalizeForComparison(current.text) == normalizeForComparison(normalizedText)
                }
                if (exactMatchIndex >= 0) {
                    val current = existing[exactMatchIndex]
                    val mergedAuthor = current.authorHandle ?: normalizedAuthor
                    val mergedSponsored = current.isSponsored || rawUnit.isSponsored
                    if (mergedAuthor != current.authorHandle || mergedSponsored != current.isSponsored) {
                        contentUnitDao.updateTextAndMetadata(
                            id = current.id,
                            text = current.text,
                            authorHandle = mergedAuthor,
                            isSponsored = mergedSponsored,
                        )
                        existing[exactMatchIndex] = current.copy(
                            authorHandle = mergedAuthor,
                            isSponsored = mergedSponsored,
                        )
                        mutations++
                    }
                    continue
                }

                // 2. Check if an existing truncated caption in this Session is being expanded in place.
                if (rawUnit.contentType != ContentType.COMMENT) {
                    val expandableIndex = existing.indexOfFirst { current ->
                        typesCompatibleForDedup(current.contentType, rawUnit.contentType) &&
                            authorsCompatible(current.authorHandle, normalizedAuthor) &&
                            isTruncatedCaption(current.text) &&
                            isExpansionMatch(
                                truncatedText = current.text,
                                candidateExpandedText = normalizedText,
                            )
                    }
                    if (expandableIndex >= 0) {
                        val current = existing[expandableIndex]
                        val mergedAuthor = current.authorHandle ?: normalizedAuthor
                        val mergedSponsored = current.isSponsored || rawUnit.isSponsored
                        contentUnitDao.updateTextAndMetadata(
                            id = current.id,
                            text = normalizedText,
                            authorHandle = mergedAuthor,
                            isSponsored = mergedSponsored,
                        )
                        existing[expandableIndex] = current.copy(
                            text = normalizedText,
                            authorHandle = mergedAuthor,
                            isSponsored = mergedSponsored,
                        )
                        mutations++
                        continue
                    }

                    // 3. Check if incoming text is a truncated version of an already-expanded caption.
                    if (incomingTruncated && incomingPrefix.length >= MIN_PREFIX_MATCH_LENGTH) {
                        val alreadyExpanded = existing.any { current ->
                            typesCompatibleForDedup(current.contentType, rawUnit.contentType) &&
                                authorsCompatible(current.authorHandle, normalizedAuthor) &&
                                !isTruncatedCaption(current.text) &&
                                isExpansionMatch(
                                    truncatedText = normalizedText,
                                    candidateExpandedText = current.text,
                                )
                        }
                        if (alreadyExpanded) {
                            continue
                        }
                    }
                }

                // 4. Insert new Content Unit for this Session.
                val insertedId = contentUnitDao.insert(
                    ContentUnitEntity(
                        sessionId = sessionId,
                        contentType = rawUnit.contentType.name,
                        text = normalizedText,
                        authorHandle = normalizedAuthor,
                        isSponsored = rawUnit.isSponsored,
                        capturedAtMillis = capturedAtMillis,
                    ),
                )
                existing.add(
                    ContentUnit(
                        id = insertedId,
                        sessionId = sessionId,
                        contentType = rawUnit.contentType,
                        text = normalizedText,
                        authorHandle = normalizedAuthor,
                        isSponsored = rawUnit.isSponsored,
                        capturedAtMillis = capturedAtMillis,
                    ),
                )
                mutations++
            }

            mutations
        }
    }

    companion object {
        private const val MIN_PREFIX_MATCH_LENGTH = 8

        private val TRUNCATION_SUFFIX_REGEX = Regex(
            pattern = """(?:…|\.{2,3})\s*(?:more|mehr|más|plus)?\s*$|\s+more\s*$""",
            option = RegexOption.IGNORE_CASE,
        )

        private val WHITESPACE_REGEX = Regex("""\s+""")

        fun normalizeText(raw: String): String =
            raw.replace("\r\n", "\n").replace('\r', '\n').trim()

        fun normalizeAuthor(raw: String?): String? {
            val cleaned = raw
                ?.trim()
                ?.removePrefix("@")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            return cleaned
        }

        fun isTruncatedCaption(text: String): Boolean {
            val trimmed = text.trimEnd()
            if (trimmed.isEmpty()) return false
            return TRUNCATION_SUFFIX_REGEX.containsMatchIn(trimmed)
        }

        fun stripTruncationSuffix(text: String): String {
            return text.trimEnd()
                .replace(TRUNCATION_SUFFIX_REGEX, "")
                .trimEnd('.', '…', ' ', '\t', '\n')
        }

        private fun normalizeForComparison(text: String): String =
            text.trim().replace(WHITESPACE_REGEX, " ")

        private fun typesCompatibleForDedup(a: ContentType, b: ContentType): Boolean {
            if (a == b) return true
            // When a Reel's header/video scrolls off the top of the viewport, only its caption remains
            // visible and falls back to FEED_POST; deduplicate Feed Post / Reel captions together.
            return a != ContentType.COMMENT && b != ContentType.COMMENT
        }

        private fun authorsCompatible(a: String?, b: String?): Boolean {
            if (a == null || b == null) return true
            return a.equals(b, ignoreCase = true)
        }

        private fun isExpansionMatch(
            truncatedText: String,
            candidateExpandedText: String,
        ): Boolean {
            val prefix = normalizeForComparison(stripTruncationSuffix(truncatedText))
            if (prefix.length < MIN_PREFIX_MATCH_LENGTH) return false
            val candidate = normalizeForComparison(candidateExpandedText)
            return candidate.length > prefix.length && candidate.startsWith(prefix)
        }
    }
}
