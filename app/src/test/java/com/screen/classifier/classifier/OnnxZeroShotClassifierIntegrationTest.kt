package com.screen.classifier.classifier

import ai.onnxruntime.OrtSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * Focused integration tests exercising the REAL ONNX Runtime + [SentencePieceTokenizer] adapter
 * (`OnnxZeroShotClassifier`) on multilingual (English and Spanish) political vs. non-political texts.
 */
class OnnxZeroShotClassifierIntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    /**
     * Always-running end-to-end integration test that executes the real ONNX Runtime native engine
     * and real SentencePiece protobuf tokenizer on English & Spanish political vs. non-political
     * examples using a self-contained ONNX NLI embedding model.
     */
    @Test
    fun `real ONNX Runtime and SentencePiece adapter separates multilingual political vs non-political examples`() =
        runTest {
            val spmPieces = listOf(
                SentencePieceTokenizerTest.Companion.TestPiece("[PAD]", 0f, SentencePieceTokenizer.TYPE_CONTROL),
                SentencePieceTokenizerTest.Companion.TestPiece("[CLS]", 0f, SentencePieceTokenizer.TYPE_CONTROL),
                SentencePieceTokenizerTest.Companion.TestPiece("[SEP]", 0f, SentencePieceTokenizer.TYPE_CONTROL),
                SentencePieceTokenizerTest.Companion.TestPiece("[UNK]", 0f, SentencePieceTokenizer.TYPE_UNKNOWN),
                // Political tokens (English + Spanish)
                SentencePieceTokenizerTest.Companion.TestPiece("\u2581parliament", -1.0f), // id 4
                SentencePieceTokenizerTest.Companion.TestPiece("\u2581election", -1.0f),   // id 5
                SentencePieceTokenizerTest.Companion.TestPiece("\u2581congreso", -1.0f),   // id 6
                SentencePieceTokenizerTest.Companion.TestPiece("\u2581reforma", -1.0f),    // id 7
                // Non-political tokens (English + Spanish)
                SentencePieceTokenizerTest.Companion.TestPiece("\u2581chocolate", -1.0f),  // id 8
                SentencePieceTokenizerTest.Companion.TestPiece("\u2581cake", -1.0f),       // id 9
                SentencePieceTokenizerTest.Companion.TestPiece("\u2581playa", -1.0f),      // id 10
                SentencePieceTokenizerTest.Companion.TestPiece("\u2581amigos", -1.0f),     // id 11
                // Hypothesis tokens
                SentencePieceTokenizerTest.Companion.TestPiece("\u2581politics", -1.0f),   // id 12
            )

            val spmFile = File(tempFolder.root, "spm.model").apply {
                writeBytes(SentencePieceTokenizerTest.buildTestSentencePieceProto(spmPieces))
            }

            // Build a real ONNX graph: Gather(weights[vocab, 3], input_ids) -> ReduceSum(axis=1) -> logits[1, 3]
            val weights = FloatArray(spmPieces.size * 3)
            fun setWeight(id: Int, entailment: Float, neutral: Float, contradiction: Float) {
                weights[id * 3] = entailment
                weights[id * 3 + 1] = neutral
                weights[id * 3 + 2] = contradiction
            }
            for (id in listOf(4, 5, 6, 7)) {
                setWeight(id, entailment = 2.0f, neutral = 0.0f, contradiction = -2.0f)
            }
            for (id in listOf(8, 9, 10, 11)) {
                setWeight(id, entailment = -2.0f, neutral = 0.0f, contradiction = 2.0f)
            }

            val onnxFile = File(tempFolder.root, "tiny_nli.onnx").apply {
                writeBytes(buildTinyNliOnnxModel(vocabSize = spmPieces.size, weights = weights))
            }

            OnnxZeroShotClassifier.load(
                onnxModelFile = onnxFile,
                tokenizerFile = spmFile,
            ).use { classifier ->
                val enPolitical = classifier.classify(
                    text = "parliament election",
                    candidateLabels = listOf("politics"),
                ).probabilityFor("politics")!!

                val enNonPolitical = classifier.classify(
                    text = "chocolate cake",
                    candidateLabels = listOf("politics"),
                ).probabilityFor("politics")!!

                val esPolitical = classifier.classify(
                    text = "congreso reforma",
                    candidateLabels = listOf("politics"),
                ).probabilityFor("politics")!!

                val esNonPolitical = classifier.classify(
                    text = "playa amigos",
                    candidateLabels = listOf("politics"),
                ).probabilityFor("politics")!!

                assertTrue("Expected EN political > 0.85, got $enPolitical", enPolitical > 0.85f)
                assertTrue("Expected EN non-political < 0.15, got $enNonPolitical", enNonPolitical < 0.15f)
                assertTrue("Expected ES political > 0.85, got $esPolitical", esPolitical > 0.85f)
                assertTrue("Expected ES non-political < 0.15, got $esNonPolitical", esNonPolitical < 0.15f)
            }
        }

    @Test
    fun `close during classify lets the running classification finish on a live session`() = runTest {
        val pieces = listOf("[PAD]", "[CLS]", "[SEP]", "[UNK]").map {
            SentencePieceTokenizerTest.Companion.TestPiece(it, 0f, SentencePieceTokenizer.TYPE_CONTROL)
        } + SentencePieceTokenizerTest.Companion.TestPiece("\u2581politics", -1.0f)
        val spmFile = File(tempFolder.root, "spm.model").apply {
            writeBytes(SentencePieceTokenizerTest.buildTestSentencePieceProto(pieces))
        }
        val onnxFile = File(tempFolder.root, "tiny_nli.onnx").apply {
            writeBytes(buildTinyNliOnnxModel(vocabSize = pieces.size, weights = FloatArray(pieces.size * 3)))
        }
        val inferenceThread = AtomicReference<Thread>()
        val executor = Executors.newSingleThreadExecutor { task -> Thread(task).also(inferenceThread::set) }

        executor.asCoroutineDispatcher().use { dispatcher ->
            val classifier = OnnxZeroShotClassifier.load(onnxFile, spmFile, inferenceDispatcher = dispatcher)
            // One inference per label: enough of them that close() lands in the middle.
            val labels = List(20_000) { "politics" }
            val running = async(Dispatchers.Default) {
                classifier.classify("politics", labels, ZeroShotClassifier.DEFAULT_HYPOTHESIS_TEMPLATE)
            }
            while (running.isActive &&
                inferenceThread.get()?.stackTrace.orEmpty().none { it.className == OrtSession::class.java.name }
            ) {
                Thread.onSpinWait()
            }

            classifier.close()

            assertEquals(labels.size, running.await().scores.size)
            classifier.close()
            val afterClose = runCatching { classifier.classify("politics", listOf("politics")) }
            assertTrue("Got $afterClose", afterClose.exceptionOrNull() is IllegalStateException)
        }
    }

    /**
     * Full-model integration test against the exported INT8 `MoritzLaurer/mDeBERTa-v3-base-mnli-xnli`
     * artifacts produced by `scripts/export_model.py`.
     *
     * Runs automatically when `exported_model/model_quantized.onnx` and `exported_model/spm.model`
     * exist locally (or when `CLASSIFIER_MODEL_DIR` points to them).
     */
    @Test
    fun `exported mDeBERTa-v3 INT8 model separates English and Spanish political vs non-political examples`() =
        runTest {
            val modelDir = resolveExportedModelDir()
            val onnxFile = modelDir?.let { File(it, "model_quantized.onnx") }
            val spmFile = modelDir?.let { File(it, "spm.model") }
            val configFile = modelDir?.let { File(it, "model_config.json") }?.takeIf { it.exists() }

            assumeTrue(
                "Skipping full mDeBERTa-v3 test: export artifacts not found. " +
                    "Run `python3 scripts/export_model.py --output-dir exported_model` to enable.",
                onnxFile != null && onnxFile.exists() && spmFile != null && spmFile.exists(),
            )

            val tokenizer = SentencePieceTokenizer.fromFile(spmFile!!, ModelConfig.fromFileOrDefault(configFile))
            val pair = tokenizer.encodePair(
                premise = "The parliament voted today on a new tax reform bill proposed by the prime minister.",
                hypothesis = "This example is politics.",
            )
            val expectedIds = longArrayOf(
                1, 487, 260, 133468, 260, 45225, 7884, 352, 260, 263, 1547, 11578,
                19497, 32885, 5472, 346, 456, 288, 22894, 24242, 261, 2, 1495, 11311, 340, 77540, 261, 2,
            )
            org.junit.Assert.assertArrayEquals(
                "Tokenizer parity mismatch!\nExpected: ${expectedIds.contentToString()}\nActual:   ${pair.inputIds.contentToString()}",
                expectedIds,
                pair.inputIds,
            )

            OnnxZeroShotClassifier.load(
                onnxModelFile = onnxFile!!,
                tokenizerFile = spmFile,
                configFile = configFile,
            ).use { classifier ->
                val enPolitical = classifier.classify(
                    text = "The parliament voted today on a new tax reform bill proposed by the prime minister.",
                    candidateLabels = listOf("politics"),
                ).probabilityFor("politics")!!

                val enNonPolitical = classifier.classify(
                    text = "I baked a chocolate cake with strawberries for my sister's birthday.",
                    candidateLabels = listOf("politics"),
                ).probabilityFor("politics")!!

                val esPolitical = classifier.classify(
                    text = "El congreso aprobó la nueva reforma electoral tras un intenso debate entre los partidos políticos.",
                    candidateLabels = listOf("politics"),
                ).probabilityFor("politics")!!

                val esNonPolitical = classifier.classify(
                    text = "Fuimos a la playa el domingo y vimos un atardecer increíble con amigos.",
                    candidateLabels = listOf("politics"),
                ).probabilityFor("politics")!!

                assertTrue("Expected EN political > 0.70, got $enPolitical", enPolitical > 0.70f)
                assertTrue("Expected EN non-political < 0.30, got $enNonPolitical", enNonPolitical < 0.30f)
                assertTrue("Expected ES political > 0.70, got $esPolitical", esPolitical > 0.70f)
                assertTrue("Expected ES non-political < 0.30, got $esNonPolitical", esNonPolitical < 0.30f)
            }
        }

    private fun resolveExportedModelDir(): File? {
        val envDir = System.getenv("CLASSIFIER_MODEL_DIR")?.takeIf { it.isNotBlank() }?.let { File(it) }
        if (envDir != null && envDir.isDirectory) return envDir

        val candidates = listOf(
            File("exported_model"),
            File("../exported_model"),
        )
        return candidates.firstOrNull { File(it, "model_quantized.onnx").exists() }
    }

    /**
     * Builds a minimal, valid ONNX opset-13 protobuf graph:
     *   gathered = Gather(W, input_ids, axis=0)   // [1, seq_len, 3]
     *   logits   = ReduceSum(gathered, axes=[1], keepdims=0) // [1, 3]
     */
    private fun buildTinyNliOnnxModel(vocabSize: Int, weights: FloatArray): ByteArray {
        val weightTensor = ByteArrayOutputStream().apply {
            writeVarintField(1, vocabSize.toLong()) // dims[0]
            writeVarintField(1, 3L)                 // dims[1]
            writeVarintField(2, 1L)                 // data_type = FLOAT (1)
            for (w in weights) {
                writeFixed32Float(4, w)             // float_data
            }
            writeStringField(8, "W")                // name
        }.toByteArray()

        val axesTensor = ByteArrayOutputStream().apply {
            writeVarintField(1, 1L)                 // dims = [1]
            writeVarintField(2, 7L)                 // data_type = INT64 (7)
            writeVarintField(7, 1L)                 // int64_data = [1]
            writeStringField(8, "axes")             // name
        }.toByteArray()

        val gatherAxisAttr = ByteArrayOutputStream().apply {
            writeStringField(1, "axis")
            writeVarintField(3, 0L)                 // i = 0
            writeVarintField(20, 2L)                // type = INT (2)
        }.toByteArray()

        val gatherNode = ByteArrayOutputStream().apply {
            writeStringField(1, "W")
            writeStringField(1, "input_ids")
            writeStringField(2, "gathered")
            writeStringField(4, "Gather")
            writeLengthDelimited(5, gatherAxisAttr)
        }.toByteArray()

        val keepdimsAttr = ByteArrayOutputStream().apply {
            writeStringField(1, "keepdims")
            writeVarintField(3, 0L)                 // i = 0
            writeVarintField(20, 2L)                // type = INT (2)
        }.toByteArray()

        val reduceSumNode = ByteArrayOutputStream().apply {
            writeStringField(1, "gathered")
            writeStringField(1, "axes")
            writeStringField(2, "logits")
            writeStringField(4, "ReduceSum")
            writeLengthDelimited(5, keepdimsAttr)
        }.toByteArray()

        fun valueInfo(name: String, elemType: Int, dims: List<Long?>): ByteArray {
            val shape = ByteArrayOutputStream().apply {
                for (d in dims) {
                    val dimMsg = ByteArrayOutputStream().apply {
                        if (d != null) writeVarintField(1, d) else writeStringField(2, "seq")
                    }.toByteArray()
                    writeLengthDelimited(1, dimMsg)
                }
            }.toByteArray()
            val tensorType = ByteArrayOutputStream().apply {
                writeVarintField(1, elemType.toLong())
                writeLengthDelimited(2, shape)
            }.toByteArray()
            val typeProto = ByteArrayOutputStream().apply {
                writeLengthDelimited(1, tensorType)
            }.toByteArray()
            return ByteArrayOutputStream().apply {
                writeStringField(1, name)
                writeLengthDelimited(2, typeProto)
            }.toByteArray()
        }

        val graph = ByteArrayOutputStream().apply {
            writeLengthDelimited(1, gatherNode)
            writeLengthDelimited(1, reduceSumNode)
            writeStringField(2, "tiny_nli_graph")
            writeLengthDelimited(5, weightTensor)
            writeLengthDelimited(5, axesTensor)
            writeLengthDelimited(11, valueInfo("input_ids", 7, listOf(1L, null)))
            writeLengthDelimited(11, valueInfo("attention_mask", 7, listOf(1L, null)))
            writeLengthDelimited(12, valueInfo("logits", 1, listOf(1L, 3L)))
        }.toByteArray()

        val opsetImport = ByteArrayOutputStream().apply {
            writeStringField(1, "")
            writeVarintField(2, 13L)
        }.toByteArray()

        return ByteArrayOutputStream().apply {
            writeVarintField(1, 7L)                 // ir_version = 7
            writeLengthDelimited(7, graph)          // graph
            writeLengthDelimited(8, opsetImport)    // opset_import
        }.toByteArray()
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

    private fun ByteArrayOutputStream.writeStringField(fieldNumber: Int, text: String) {
        writeLengthDelimited(fieldNumber, text.toByteArray(Charsets.UTF_8))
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
