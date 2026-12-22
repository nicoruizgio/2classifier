package com.screen.classifier.classifier

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.text.Normalizer

data class EncodedPair(
    val inputIds: LongArray,
    val attentionMask: LongArray,
)

/**
 * Pure-Kotlin SentencePiece Unigram tokenizer that parses standard `spm.model` protobuf files
 * directly without native JNI dependencies, working identically on Android and JVM tests.
 */
class SentencePieceTokenizer internal constructor(
    private val pieces: List<Piece>,
    private val addDummyPrefix: Boolean,
    private val removeExtraWhitespaces: Boolean,
    val clsTokenId: Int,
    val sepTokenId: Int,
    val padTokenId: Int,
    val unkTokenId: Int,
) {
    internal data class Piece(
        val text: String,
        val score: Float,
        val type: Int,
    )

    private val vocabMap: HashMap<String, Int> = HashMap(pieces.size * 4 / 3 + 1)
    private val firstCharMaxLen: HashMap<Char, Int> = HashMap()
    private val byteFallbackIds: IntArray = IntArray(256) { -1 }
    private val unknownPenalty: Float

    init {
        var minScore = 0f
        for (index in pieces.indices) {
            val piece = pieces[index]
            when (piece.type) {
                TYPE_NORMAL, TYPE_USER_DEFINED -> {
                    if (piece.text.isNotEmpty()) {
                        vocabMap[piece.text] = index
                        val first = piece.text[0]
                        val prev = firstCharMaxLen[first] ?: 0
                        if (piece.text.length > prev) {
                            firstCharMaxLen[first] = piece.text.length
                        }
                        if (piece.score < minScore) {
                            minScore = piece.score
                        }
                    }
                }
                TYPE_BYTE -> {
                    val byteVal = parseByteToken(piece.text)
                    if (byteVal != null) {
                        byteFallbackIds[byteVal] = index
                    }
                }
            }
        }
        unknownPenalty = minScore - 10.0f
    }

    val vocabSize: Int get() = pieces.size

    fun normalize(text: String): String {
        if (text.isEmpty()) return ""
        var normalized = Normalizer.normalize(text, Normalizer.Form.NFKC)
        if (removeExtraWhitespaces) {
            normalized = normalized.trim().replace(WHITESPACE_REGEX, " ")
        }
        if (normalized.isEmpty()) return ""
        normalized = normalized.replace(' ', SPIECE_UNDERLINE)
        if (addDummyPrefix && normalized[0] != SPIECE_UNDERLINE) {
            normalized = SPIECE_UNDERLINE + normalized
        }
        return normalized
    }

    /**
     * Viterbi Unigram segmentation producing SentencePiece token IDs (without special tokens).
     */
    fun encode(text: String): IntArray {
        val normalized = normalize(text)
        val n = normalized.length
        if (n == 0) return IntArray(0)

        val bestScore = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }
        val bestPrev = IntArray(n + 1) { -1 }
        val bestTokenId = IntArray(n + 1) { unkTokenId }
        bestScore[0] = 0f

        for (i in 0 until n) {
            val currentScore = bestScore[i]
            if (currentScore == Float.NEGATIVE_INFINITY) continue

            val maxLenForChar = firstCharMaxLen[normalized[i]] ?: 0
            val endLimit = minOf(n, i + maxLenForChar)
            var matchedAny = false

            for (j in (i + 1)..endLimit) {
                val sub = normalized.substring(i, j)
                val id = vocabMap[sub]
                if (id != null) {
                    matchedAny = true
                    val candidateScore = currentScore + pieces[id].score
                    if (candidateScore > bestScore[j]) {
                        bestScore[j] = candidateScore
                        bestPrev[j] = i
                        bestTokenId[j] = id
                    }
                }
            }

            if (!matchedAny) {
                val cpLen = Character.charCount(normalized.codePointAt(i))
                val nextIdx = minOf(n, i + cpLen)
                val candidateScore = currentScore + unknownPenalty
                if (candidateScore > bestScore[nextIdx]) {
                    bestScore[nextIdx] = candidateScore
                    bestPrev[nextIdx] = i
                    bestTokenId[nextIdx] = UNK_SENTINEL
                }
            }
        }

        // Backtrack from n -> 0
        val segments = ArrayList<Pair<Int, Int>>()
        var pos = n
        while (pos > 0) {
            val prev = bestPrev[pos]
            if (prev < 0) {
                // Fallback safety guard
                segments.add(pos - 1 to UNK_SENTINEL)
                pos -= 1
            } else {
                segments.add(prev to bestTokenId[pos])
                pos = prev
            }
        }
        segments.reverse()

        val result = ArrayList<Int>(segments.size)
        var lastWasUnk = false
        for (idx in segments.indices) {
            val (start, tokenId) = segments[idx]
            val end = if (idx + 1 < segments.size) segments[idx + 1].first else n
            if (tokenId == UNK_SENTINEL) {
                val utf8Bytes = normalized.substring(start, end).toByteArray(Charsets.UTF_8)
                val canByteFallback = utf8Bytes.all { byteFallbackIds[it.toInt() and 0xFF] >= 0 }
                if (canByteFallback) {
                    for (b in utf8Bytes) {
                        result.add(byteFallbackIds[b.toInt() and 0xFF])
                    }
                    lastWasUnk = false
                } else if (!lastWasUnk) {
                    result.add(unkTokenId)
                    lastWasUnk = true
                }
            } else {
                result.add(tokenId)
                lastWasUnk = false
            }
        }

        return result.toIntArray()
    }

    /**
     * Encodes a (premise, hypothesis) pair as:
     * `[CLS] <premise> [SEP] <hypothesis> [SEP]`
     * Truncates premise first so the hypothesis is preserved whenever possible.
     */
    fun encodePair(
        premise: String,
        hypothesis: String,
        maxLength: Int = ModelConfig.DEFAULT_MAX_LENGTH,
    ): EncodedPair {
        val effectiveMax = maxLength.coerceAtLeast(4)
        val budget = effectiveMax - 3 // [CLS], [SEP], [SEP]

        val rawPremise = encode(premise)
        val rawHypothesis = encode(hypothesis)

        val hypothesisLen = minOf(rawHypothesis.size, budget)
        val premiseLen = minOf(rawPremise.size, budget - hypothesisLen)

        val totalLen = premiseLen + hypothesisLen + 3
        val inputIds = LongArray(totalLen)
        val attentionMask = LongArray(totalLen) { 1L }

        var cursor = 0
        inputIds[cursor++] = clsTokenId.toLong()
        for (i in 0 until premiseLen) {
            inputIds[cursor++] = rawPremise[i].toLong()
        }
        inputIds[cursor++] = sepTokenId.toLong()
        for (i in 0 until hypothesisLen) {
            inputIds[cursor++] = rawHypothesis[i].toLong()
        }
        inputIds[cursor] = sepTokenId.toLong()

        return EncodedPair(
            inputIds = inputIds,
            attentionMask = attentionMask,
        )
    }

    companion object {
        private const val SPIECE_UNDERLINE = '\u2581'
        private val WHITESPACE_REGEX = Regex("\\s+")

        internal const val TYPE_NORMAL = 1
        internal const val TYPE_UNKNOWN = 2
        internal const val TYPE_CONTROL = 3
        internal const val TYPE_USER_DEFINED = 4
        internal const val TYPE_UNUSED = 5
        internal const val TYPE_BYTE = 6

        private const val UNK_SENTINEL = -2

        fun fromFile(
            file: File,
            config: ModelConfig = ModelConfig(),
        ): SentencePieceTokenizer {
            require(file.exists() && file.isFile) {
                "SentencePiece model file not found: ${file.absolutePath}"
            }
            return file.inputStream().use { fromStream(it, config) }
        }

        fun fromBytes(
            bytes: ByteArray,
            config: ModelConfig = ModelConfig(),
        ): SentencePieceTokenizer =
            ByteArrayInputStream(bytes).use { fromStream(it, config) }

        fun fromStream(
            input: InputStream,
            config: ModelConfig = ModelConfig(),
        ): SentencePieceTokenizer {
            val parsed = SentencePieceModelProtoParser.parse(input.readBytes())
            require(parsed.pieces.isNotEmpty()) {
                "SentencePiece model contains no vocabulary pieces"
            }

            fun findPiece(vararg names: String): Int? {
                for (name in names) {
                    val idx = parsed.pieces.indexOfFirst { it.text == name }
                    if (idx >= 0) return idx
                }
                return null
            }

            val clsId = config.clsTokenId
                ?: findPiece("[CLS]", "<s>")
                ?: parsed.bosId.takeIf { it >= 0 }
                ?: 1
            val sepId = config.sepTokenId
                ?: findPiece("[SEP]", "</s>")
                ?: parsed.eosId.takeIf { it >= 0 }
                ?: 2
            val padId = config.padTokenId
                ?: findPiece("[PAD]", "<pad>")
                ?: parsed.padId.takeIf { it >= 0 }
                ?: 0
            val unkId = config.unkTokenId
                ?: findPiece("[UNK]", "<unk>")
                ?: parsed.unkId.takeIf { it >= 0 }
                ?: 3

            return SentencePieceTokenizer(
                pieces = parsed.pieces,
                addDummyPrefix = parsed.addDummyPrefix,
                removeExtraWhitespaces = parsed.removeExtraWhitespaces,
                clsTokenId = clsId,
                sepTokenId = sepId,
                padTokenId = padId,
                unkTokenId = unkId,
            )
        }

        private fun parseByteToken(piece: String): Int? {
            if (piece.length == 6 && piece.startsWith("<0x") && piece.endsWith(">")) {
                return piece.substring(3, 5).toIntOrNull(16)
            }
            return null
        }
    }
}

/**
 * Minimal wire-format parser for `sentencepiece.ModelProto` (`spm.model`).
 */
internal object SentencePieceModelProtoParser {

    data class ParsedModel(
        val pieces: List<SentencePieceTokenizer.Piece>,
        val unkId: Int,
        val bosId: Int,
        val eosId: Int,
        val padId: Int,
        val addDummyPrefix: Boolean,
        val removeExtraWhitespaces: Boolean,
    )

    fun parse(data: ByteArray): ParsedModel {
        val reader = ProtoReader(data, 0, data.size)
        val pieces = ArrayList<SentencePieceTokenizer.Piece>(16_384)
        var unkId = 0
        var bosId = 1
        var eosId = 2
        var padId = -1
        var addDummyPrefix = true
        var removeExtraWhitespaces = true

        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val fieldNumber = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            when {
                fieldNumber == 1 && wireType == 2 -> {
                    val len = reader.readVarint().toInt()
                    val sub = reader.slice(len)
                    pieces.add(parsePiece(sub))
                }
                fieldNumber == 2 && wireType == 2 -> {
                    val len = reader.readVarint().toInt()
                    val sub = reader.slice(len)
                    val trainer = parseTrainerSpec(sub)
                    unkId = trainer.unkId
                    bosId = trainer.bosId
                    eosId = trainer.eosId
                    padId = trainer.padId
                }
                fieldNumber == 3 && wireType == 2 -> {
                    val len = reader.readVarint().toInt()
                    val sub = reader.slice(len)
                    val norm = parseNormalizerSpec(sub)
                    addDummyPrefix = norm.addDummyPrefix
                    removeExtraWhitespaces = norm.removeExtraWhitespaces
                }
                else -> reader.skipField(wireType)
            }
        }

        return ParsedModel(
            pieces = pieces,
            unkId = unkId,
            bosId = bosId,
            eosId = eosId,
            padId = padId,
            addDummyPrefix = addDummyPrefix,
            removeExtraWhitespaces = removeExtraWhitespaces,
        )
    }

    private fun parsePiece(reader: ProtoReader): SentencePieceTokenizer.Piece {
        var text = ""
        var score = 0f
        var type = SentencePieceTokenizer.TYPE_NORMAL

        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val fieldNumber = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            when {
                fieldNumber == 1 && wireType == 2 -> text = reader.readString()
                fieldNumber == 2 && wireType == 5 -> score = reader.readFloat()
                fieldNumber == 3 && wireType == 0 -> type = reader.readVarint().toInt()
                else -> reader.skipField(wireType)
            }
        }
        return SentencePieceTokenizer.Piece(text = text, score = score, type = type)
    }

    private data class TrainerSpec(
        val unkId: Int,
        val bosId: Int,
        val eosId: Int,
        val padId: Int,
    )

    private fun parseTrainerSpec(reader: ProtoReader): TrainerSpec {
        var unkId = 0
        var bosId = 1
        var eosId = 2
        var padId = -1

        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val fieldNumber = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            when {
                fieldNumber == 40 && wireType == 0 -> unkId = reader.readVarint().toInt()
                fieldNumber == 41 && wireType == 0 -> bosId = reader.readVarint().toInt()
                fieldNumber == 42 && wireType == 0 -> eosId = reader.readVarint().toInt()
                fieldNumber == 43 && wireType == 0 -> padId = reader.readVarint().toInt()
                else -> reader.skipField(wireType)
            }
        }
        return TrainerSpec(unkId = unkId, bosId = bosId, eosId = eosId, padId = padId)
    }

    private data class NormalizerSpec(
        val addDummyPrefix: Boolean,
        val removeExtraWhitespaces: Boolean,
    )

    private fun parseNormalizerSpec(reader: ProtoReader): NormalizerSpec {
        var addDummyPrefix = true
        var removeExtraWhitespaces = true

        while (reader.hasRemaining()) {
            val tag = reader.readVarint()
            val fieldNumber = (tag ushr 3).toInt()
            val wireType = (tag and 0x7L).toInt()
            when {
                fieldNumber == 3 && wireType == 0 -> addDummyPrefix = reader.readVarint() != 0L
                fieldNumber == 4 && wireType == 0 -> removeExtraWhitespaces = reader.readVarint() != 0L
                else -> reader.skipField(wireType)
            }
        }
        return NormalizerSpec(
            addDummyPrefix = addDummyPrefix,
            removeExtraWhitespaces = removeExtraWhitespaces,
        )
    }

    private class ProtoReader(
        private val data: ByteArray,
        private var pos: Int,
        private val limit: Int,
    ) {
        fun hasRemaining(): Boolean = pos < limit

        fun readVarint(): Long {
            var result = 0L
            var shift = 0
            while (shift < 64) {
                require(pos < limit) { "Unexpected EOF while reading protobuf varint" }
                val b = data[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
            }
            throw IllegalArgumentException("Malformed protobuf varint")
        }

        fun readFloat(): Float {
            require(pos + 4 <= limit) { "Unexpected EOF while reading protobuf float" }
            val bits = (data[pos].toInt() and 0xFF) or
                ((data[pos + 1].toInt() and 0xFF) shl 8) or
                ((data[pos + 2].toInt() and 0xFF) shl 16) or
                ((data[pos + 3].toInt() and 0xFF) shl 24)
            pos += 4
            return Float.fromBits(bits)
        }

        fun readString(): String {
            val len = readVarint().toInt()
            require(len >= 0 && pos + len <= limit) { "Invalid protobuf string length: $len" }
            val str = String(data, pos, len, Charsets.UTF_8)
            pos += len
            return str
        }

        fun slice(len: Int): ProtoReader {
            require(len >= 0 && pos + len <= limit) { "Invalid protobuf message length: $len" }
            val sub = ProtoReader(data, pos, pos + len)
            pos += len
            return sub
        }

        fun skipField(wireType: Int) {
            when (wireType) {
                0 -> readVarint()
                1 -> {
                    require(pos + 8 <= limit) { "Unexpected EOF skipping 64-bit field" }
                    pos += 8
                }
                2 -> {
                    val len = readVarint().toInt()
                    require(len >= 0 && pos + len <= limit) { "Invalid length-delimited field: $len" }
                    pos += len
                }
                5 -> {
                    require(pos + 4 <= limit) { "Unexpected EOF skipping 32-bit field" }
                    pos += 4
                }
                else -> throw IllegalArgumentException("Unsupported protobuf wire type: $wireType")
            }
        }
    }
}
