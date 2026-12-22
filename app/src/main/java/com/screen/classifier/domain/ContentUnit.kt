package com.screen.classifier.domain

/**
 * The kind of text Content Unit encountered on Instagram during a Session.
 */
enum class ContentType(val displayLabel: String) {
    FEED_POST("Feed Post"),
    REEL("Reel"),
    COMMENT("Comment"),
    ;

    companion object {
        fun fromStorageValue(raw: String): ContentType =
            entries.firstOrNull { it.name == raw } ?: FEED_POST
    }
}

/**
 * A single piece of text encountered on Instagram during a Session — either a Feed Post,
 * a Reel, or a standalone Comment — deduplicated within that Session and updated in place
 * if truncated text is later expanded.
 */
data class ContentUnit(
    val id: Long,
    val sessionId: Long,
    val contentType: ContentType,
    val text: String,
    val authorHandle: String?,
    val isSponsored: Boolean,
    val capturedAtMillis: Long,
)

/**
 * A Content Unit extracted from a single Instagram accessibility tree snapshot before persistence.
 */
data class ParsedContentUnit(
    val contentType: ContentType,
    val text: String,
    val authorHandle: String? = null,
    val isSponsored: Boolean = false,
    val isTruncated: Boolean = false,
)
