package com.screen.classifier.classifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalLlmContextTruncatorTest {

    // Deterministic 1-token-per-char counter for exact budget verification.
    private val charTokenCounter: (String) -> Int = { it.length }

    @Test
    fun `returns input unchanged when within context budget`() {
        val input = LocalLlmPromptInput(
            promptPrefix = "System instructions:\n",
            unitSuffix = "Short Instagram caption",
            trailingCue = "\nAnswer:",
        )

        val result = LocalLlmContextTruncator.truncate(
            input = input,
            maxPromptTokens = 100,
            tokenCounter = charTokenCounter,
        )

        assertFalse(result.wasTruncated)
        assertEquals(input.promptPrefix, result.promptPrefix)
        assertEquals(input.unitSuffix, result.unitSuffix)
        assertEquals(input.trailingCue, result.trailingCue)
    }

    @Test
    fun `truncates oversized unitSuffix while preserving promptPrefix and trailingCue`() {
        val input = LocalLlmPromptInput(
            promptPrefix = "Classify this post:\n", // 20 chars
            unitSuffix = "A".repeat(200),
            trailingCue = "\nCode:",                // 6 chars
        )

        val maxPromptTokens = 50
        val result = LocalLlmContextTruncator.truncate(
            input = input,
            maxPromptTokens = maxPromptTokens,
            tokenCounter = charTokenCounter,
        )

        assertTrue(result.wasTruncated)
        assertEquals(input.promptPrefix, result.promptPrefix)
        assertEquals(input.trailingCue, result.trailingCue)
        val totalTokens = charTokenCounter(result.promptPrefix) +
            charTokenCounter(result.unitSuffix) +
            charTokenCounter(result.trailingCue)
        assertTrue("Expected total tokens <= $maxPromptTokens, got $totalTokens", totalTokens <= maxPromptTokens)
        assertTrue(result.unitSuffix.isNotEmpty())
        assertTrue(result.unitSuffix.endsWith("..."))
    }

    @Test
    fun `does not split UTF-16 surrogate pairs when truncating emoji-heavy text`() {
        // Each flag/emoji is 2 UTF-16 code units (high + low surrogate).
        val emojiUnit = "\uD83D\uDE80".repeat(30) // 60 UTF-16 chars
        val input = LocalLlmPromptInput(
            promptPrefix = "Prefix:", // 7 chars
            unitSuffix = emojiUnit,
            trailingCue = ":End",     // 4 chars
        )

        // Odd budget for unitSuffix (26 - 7 - 4 = 15 chars; minus 3 for "..." = 12 or odd if ellipsis differs)
        val result = LocalLlmContextTruncator.truncate(
            input = input,
            maxPromptTokens = 25, // 14 chars remaining for unitSuffix -> 11 chars before "..." (odd!)
            tokenCounter = charTokenCounter,
        )

        assertTrue(result.wasTruncated)
        val truncatedContent = result.unitSuffix.removeSuffix("...")
        // Verify no dangling high surrogate at the end of truncatedContent
        if (truncatedContent.isNotEmpty()) {
            assertFalse(
                "Truncated text ended with a dangling high surrogate",
                Character.isHighSurrogate(truncatedContent.last()),
            )
        }
        assertTrue(charTokenCounter(result.fullPrompt) <= 25)
    }

    @Test
    fun `safely truncates even when promptPrefix alone exceeds budget without crashing`() {
        val input = LocalLlmPromptInput(
            promptPrefix = "P".repeat(120),
            unitSuffix = "U".repeat(80),
            trailingCue = "\nCode:",
        )

        val result = LocalLlmContextTruncator.truncate(
            input = input,
            maxPromptTokens = 40,
            tokenCounter = charTokenCounter,
        )

        assertTrue(result.wasTruncated)
        assertEquals("", result.unitSuffix)
        assertTrue(
            "Expected full prompt <= 40 tokens, got ${charTokenCounter(result.fullPrompt)}",
            charTokenCounter(result.fullPrompt) <= 40,
        )
    }
}
