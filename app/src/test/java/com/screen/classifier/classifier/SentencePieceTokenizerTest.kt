package com.screen.classifier.classifier

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class SentencePieceTokenizerTest {

    @Test
    fun `parses spm proto and performs Viterbi unigram segmentation`() {
        val spmBytes = buildTestSentencePieceProto(
            pieces = listOf(
                TestPiece("[PAD]", 0f, SentencePieceTokenizer.TYPE_CONTROL),
                TestPiece("[CLS]", 0f, SentencePieceTokenizer.TYPE_CONTROL),
                TestPiece("[SEP]", 0f, SentencePieceTokenizer.TYPE_CONTROL),
                TestPiece("[UNK]", 0f, SentencePieceTokenizer.TYPE_UNKNOWN),
                TestPiece("\u2581", -5.0f),
                TestPiece("\u2581hello", -1.0f),
                TestPiece("\u2581world", -1.2f),
                TestPiece("hel", -4.0f),
                TestPiece("lo", -4.0f),
                TestPiece("!", -2.0f),
            ),
        )

        val tokenizer = SentencePieceTokenizer.fromBytes(spmBytes)

        assertEquals(10, tokenizer.vocabSize)
        assertEquals(1, tokenizer.clsTokenId)
        assertEquals(2, tokenizer.sepTokenId)
        assertEquals(0, tokenizer.padTokenId)
        assertEquals(3, tokenizer.unkTokenId)

        // Viterbi should prefer whole-word "▁hello" (-1.0) over "▁" + "hel" + "lo" (-13.0)
        val encoded = tokenizer.encode("  hello   world! ")
        assertArrayEquals(intArrayOf(5, 6, 9), encoded)
    }

    @Test
    fun `encodes premise and hypothesis pair with special tokens and premise-first truncation`() {
        val spmBytes = buildTestSentencePieceProto(
            pieces = listOf(
                TestPiece("[PAD]", 0f, SentencePieceTokenizer.TYPE_CONTROL),
                TestPiece("[CLS]", 0f, SentencePieceTokenizer.TYPE_CONTROL),
                TestPiece("[SEP]", 0f, SentencePieceTokenizer.TYPE_CONTROL),
                TestPiece("[UNK]", 0f, SentencePieceTokenizer.TYPE_UNKNOWN),
                TestPiece("\u2581a", -1.0f),
                TestPiece("\u2581b", -1.0f),
                TestPiece("\u2581c", -1.0f),
                TestPiece("\u2581pol", -1.0f),
            ),
        )

        val tokenizer = SentencePieceTokenizer.fromBytes(spmBytes)

        // Premise: 4 tokens (a b c a), Hypothesis: 1 token (pol)
        // maxLength = 6 => budget = 3 => hypothesis takes 1, premise truncated to 2
        val pair = tokenizer.encodePair(
            premise = "a b c a",
            hypothesis = "pol",
            maxLength = 6,
        )

        assertArrayEquals(longArrayOf(1L, 4L, 5L, 2L, 7L, 2L), pair.inputIds)
        assertArrayEquals(longArrayOf(1L, 1L, 1L, 1L, 1L, 1L), pair.attentionMask)
    }

    @Test
    fun `collapses unknown characters to unk token when no byte fallback exists`() {
        val spmBytes = buildTestSentencePieceProto(
            pieces = listOf(
                TestPiece("[PAD]", 0f, SentencePieceTokenizer.TYPE_CONTROL),
                TestPiece("[CLS]", 0f, SentencePieceTokenizer.TYPE_CONTROL),
                TestPiece("[SEP]", 0f, SentencePieceTokenizer.TYPE_CONTROL),
                TestPiece("[UNK]", 0f, SentencePieceTokenizer.TYPE_UNKNOWN),
                TestPiece("\u2581hi", -1.0f),
            ),
        )

        val tokenizer = SentencePieceTokenizer.fromBytes(spmBytes)
        val encoded = tokenizer.encode("hi ???")
        assertTrue(encoded.contains(4))
        assertTrue(encoded.contains(3))
    }

    companion object {
        data class TestPiece(
            val text: String,
            val score: Float,
            val type: Int = SentencePieceTokenizer.TYPE_NORMAL,
        )

        /**
         * Encodes a valid `sentencepiece.ModelProto` protobuf message for tests.
         */
        fun buildTestSentencePieceProto(
            pieces: List<TestPiece>,
            addDummyPrefix: Boolean = true,
            removeExtraWhitespaces: Boolean = true,
        ): ByteArray {
            val out = ByteArrayOutputStream()
            for (piece in pieces) {
                val pieceBytes = ByteArrayOutputStream().apply {
                    writeLengthDelimited(1, piece.text.toByteArray(Charsets.UTF_8))
                    writeFixed32Float(2, piece.score)
                    writeVarintField(3, piece.type.toLong())
                }.toByteArray()
                out.writeLengthDelimited(1, pieceBytes)
            }
            val normSpec = ByteArrayOutputStream().apply {
                writeVarintField(3, if (addDummyPrefix) 1L else 0L)
                writeVarintField(4, if (removeExtraWhitespaces) 1L else 0L)
            }.toByteArray()
            out.writeLengthDelimited(3, normSpec)
            return out.toByteArray()
        }

        private fun ByteArrayOutputStream.writeVarint(value: Long) {
            var v = value
            while (true) {
                if ((v and 0x7FL.inv()) == 0L) {
                    write(v.toInt())
                    return
                }
                write(((v and 0x7FL) or 0x80L).toInt())
                v = v ushr 7
            }
        }

        private fun ByteArrayOutputStream.writeVarintField(fieldNumber: Int, value: Long) {
            writeVarint((fieldNumber.toLong() shl 3) or 0L)
            writeVarint(value)
        }

        private fun ByteArrayOutputStream.writeLengthDelimited(fieldNumber: Int, payload: ByteArray) {
            writeVarint((fieldNumber.toLong() shl 3) or 2L)
            writeVarint(payload.size.toLong())
            write(payload)
        }

        private fun ByteArrayOutputStream.writeFixed32Float(fieldNumber: Int, value: Float) {
            writeVarint((fieldNumber.toLong() shl 3) or 5L)
            val bits = value.toRawBits()
            write(bits and 0xFF)
            write((bits ushr 8) and 0xFF)
            write((bits ushr 16) and 0xFF)
            write((bits ushr 24) and 0xFF)
        }
    }
}
