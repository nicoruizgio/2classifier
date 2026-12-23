package com.screen.classifier.classifier

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream

class LocalModelStoreAndClassifierManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `LocalModelStore imports, replaces previous artifacts, and clears cleanly`() {
        val store = LocalModelStore(tempFolder.newFolder("models"))
        assertFalse(store.snapshot.value.isComplete)

        store.importStream(
            input = ByteArrayInputStream(byteArrayOf(1, 2, 3)),
            targetFileName = "first.onnx",
            replaceExtension = ".onnx",
        )
        assertEquals("first.onnx", store.snapshot.value.onnxModel?.name)
        assertFalse(store.snapshot.value.isComplete)

        // Importing a second .onnx replaces the previous one
        store.importStream(
            input = ByteArrayInputStream(byteArrayOf(4, 5, 6, 7)),
            targetFileName = "model_quantized.onnx",
            replaceExtension = ".onnx",
        )
        assertEquals("model_quantized.onnx", store.snapshot.value.onnxModel?.name)
        assertEquals(4L, store.snapshot.value.onnxModel?.sizeBytes)

        store.importStream(
            input = ByteArrayInputStream(byteArrayOf(9, 8)),
            targetFileName = "spm.model",
            replaceExtension = ".model",
        )
        assertTrue(store.snapshot.value.isComplete)
        assertEquals("spm.model", store.snapshot.value.tokenizer?.name)

        store.clearAll()
        assertFalse(store.snapshot.value.isComplete)
        assertNull(store.snapshot.value.onnxModel)
        assertNull(store.snapshot.value.tokenizer)
    }

    @Test
    fun `ClassifierManager transitions cleanly and auto-loads on classify`() = runTest {
        val store = LocalModelStore(tempFolder.newFolder("models_mgr"))
        store.importStream(ByteArrayInputStream(byteArrayOf(1)), "model_quantized.onnx", ".onnx")
        store.importStream(ByteArrayInputStream(byteArrayOf(2)), "spm.model", ".model")

        var closed = false
        val fakeClassifier = object : ZeroShotClassifier {
            override suspend fun classify(
                text: String,
                candidateLabels: List<String>,
                hypothesisTemplate: String,
            ): ZeroShotClassificationResult = ZeroShotClassificationResult(
                text = text,
                hypothesisTemplate = hypothesisTemplate,
                scores = candidateLabels.map { label ->
                    LabelScore(label, if (label == "politics") 0.92f else 0.08f)
                },
            )

            override fun close() {
                closed = true
            }
        }

        val manager = ClassifierManager(
            modelStore = store,
            ioDispatcher = Dispatchers.Unconfined,
            loader = { _, _, _ ->
                LoadedClassifierHandle(
                    classifier = fakeClassifier,
                    modelId = "MoritzLaurer/mDeBERTa-v3-base-mnli-xnli",
                )
            },
        )

        assertTrue(manager.status.value is ClassifierStatus.ReadyToLoad)

        val result = manager.classify(
            text = "Parliament passed the budget bill.",
            candidateLabels = listOf("politics", "sports"),
        )
        assertTrue(result.isSuccess)
        assertTrue(manager.status.value is ClassifierStatus.Loaded)
        assertEquals(0.92f, result.getOrThrow().probabilityFor("politics")!!, 0.0001f)

        manager.unloadModel()
        assertTrue(closed)
        assertTrue(manager.status.value is ClassifierStatus.ReadyToLoad)
    }

    @Test
    fun `ClassifierManager rethrows a cancelled load and can load again`() = runTest {
        val store = LocalModelStore(tempFolder.newFolder("models_cancel_load"))
        store.importStream(ByteArrayInputStream(byteArrayOf(1)), "model_quantized.onnx", ".onnx")
        store.importStream(ByteArrayInputStream(byteArrayOf(2)), "spm.model", ".model")

        var cancelLoader = false
        var closedCount = 0
        val manager = ClassifierManager(
            modelStore = store,
            ioDispatcher = Dispatchers.Unconfined,
            loader = { _, _, _ ->
                if (cancelLoader) throw CancellationException("Load cancelled")
                LoadedClassifierHandle(
                    classifier = object : ZeroShotClassifier {
                        override suspend fun classify(
                            text: String,
                            candidateLabels: List<String>,
                            hypothesisTemplate: String,
                        ): ZeroShotClassificationResult = error("Not used")

                        override fun close() {
                            closedCount++
                        }
                    },
                    modelId = "test-model",
                )
            },
        )
        assertTrue(manager.loadModel().isSuccess)

        cancelLoader = true
        try {
            manager.loadModel()
            fail("Expected CancellationException from loadModel()")
        } catch (expected: CancellationException) {
            assertEquals("Load cancelled", expected.message)
        }
        assertEquals(1, closedCount)
        assertEquals(
            ClassifierStatus.ReadyToLoad("model_quantized.onnx", "spm.model"),
            manager.status.value,
        )

        cancelLoader = false
        assertTrue(manager.loadModel().isSuccess)
        assertTrue(manager.status.value is ClassifierStatus.Loaded)
    }

    @Test
    fun `ClassifierManager closes a model that finishes loading after the load was cancelled`() = runTest {
        val store = LocalModelStore(tempFolder.newFolder("models_cancel_running_load"))
        store.importStream(ByteArrayInputStream(byteArrayOf(1)), "model_quantized.onnx", ".onnx")
        store.importStream(ByteArrayInputStream(byteArrayOf(2)), "spm.model", ".model")

        var whileLoading: () -> Unit = {}
        var loadedCount = 0
        var closedCount = 0
        val manager = ClassifierManager(
            modelStore = store,
            loader = { _, _, _ ->
                whileLoading()
                loadedCount++
                LoadedClassifierHandle(
                    classifier = object : ZeroShotClassifier {
                        override suspend fun classify(
                            text: String,
                            candidateLabels: List<String>,
                            hypothesisTemplate: String,
                        ): ZeroShotClassificationResult = error("Not used")

                        override fun close() {
                            closedCount++
                        }
                    },
                    modelId = "test-model",
                )
            },
        )

        val load = async(start = CoroutineStart.LAZY) { manager.loadModel() }
        whileLoading = { load.cancel(CancellationException("Load cancelled")) }
        try {
            load.await()
            fail("Expected CancellationException from loadModel()")
        } catch (expected: CancellationException) {
            assertEquals("Load cancelled", expected.message)
        }
        assertEquals(1, loadedCount)
        assertEquals(1, closedCount)
        assertEquals(
            ClassifierStatus.ReadyToLoad("model_quantized.onnx", "spm.model"),
            manager.status.value,
        )

        whileLoading = {}
        assertTrue(manager.loadModel().isSuccess)
        assertTrue(manager.status.value is ClassifierStatus.Loaded)
        assertEquals(1, closedCount)
    }

    @Test
    fun `ClassifierManager rethrows a cancelled classification but returns other failures`() = runTest {
        val store = LocalModelStore(tempFolder.newFolder("models_cancel_classify"))
        store.importStream(ByteArrayInputStream(byteArrayOf(1)), "model_quantized.onnx", ".onnx")
        store.importStream(ByteArrayInputStream(byteArrayOf(2)), "spm.model", ".model")

        var failure: Throwable = CancellationException("Classify cancelled")
        val manager = ClassifierManager(
            modelStore = store,
            ioDispatcher = Dispatchers.Unconfined,
            loader = { _, _, _ ->
                LoadedClassifierHandle(
                    classifier = object : ZeroShotClassifier {
                        override suspend fun classify(
                            text: String,
                            candidateLabels: List<String>,
                            hypothesisTemplate: String,
                        ): ZeroShotClassificationResult = throw failure

                        override fun close() = Unit
                    },
                    modelId = "test-model",
                )
            },
        )

        try {
            manager.classify("Some text", listOf("politics"))
            fail("Expected CancellationException from classify()")
        } catch (expected: CancellationException) {
            assertEquals("Classify cancelled", expected.message)
        }

        failure = IllegalArgumentException("Bad input")
        assertEquals("Bad input", manager.classify("Some text", listOf("politics")).exceptionOrNull()?.message)
    }

    @Test
    fun `computeEntailmentProbability uses numerically stable 2-way softmax over entailment vs contradiction`() {
        val highEntailment = OnnxZeroShotClassifier.computeEntailmentProbability(
            logits = floatArrayOf(3.0f, 0.1f, -2.0f),
            entailmentId = 0,
            contradictionId = 2,
        )
        assertTrue("Expected > 0.99, got $highEntailment", highEntailment > 0.99f)

        val lowEntailment = OnnxZeroShotClassifier.computeEntailmentProbability(
            logits = floatArrayOf(-2.5f, 0.2f, 2.5f),
            entailmentId = 0,
            contradictionId = 2,
        )
        assertTrue("Expected < 0.01, got $lowEntailment", lowEntailment < 0.01f)

        val equal = OnnxZeroShotClassifier.computeEntailmentProbability(
            logits = floatArrayOf(1.0f, 5.0f, 1.0f),
            entailmentId = 0,
            contradictionId = 2,
        )
        assertEquals(0.5f, equal, 0.0001f)
    }

    @Test
    fun `formatHypothesis substitutes placeholder or appends label`() {
        assertEquals(
            "This example is politics.",
            OnnxZeroShotClassifier.formatHypothesis("This example is {}.", "politics"),
        )
        assertEquals(
            "Topic: politics",
            OnnxZeroShotClassifier.formatHypothesis("Topic:", "politics"),
        )
    }

    @Test
    fun `ModelConfig parses exported json metadata`() {
        val json = """
            {
              "model_id": "MoritzLaurer/mDeBERTa-v3-base-mnli-xnli",
              "entailment_id": 0,
              "neutral_id": 1,
              "contradiction_id": 2,
              "max_length": 256,
              "cls_token_id": 1,
              "sep_token_id": 2,
              "pad_token_id": 0,
              "unk_token_id": 3
            }
        """.trimIndent()
        val config = ModelConfig.fromJson(json)
        assertEquals("MoritzLaurer/mDeBERTa-v3-base-mnli-xnli", config.modelId)
        assertEquals(0, config.entailmentId)
        assertEquals(2, config.contradictionId)
        assertEquals(256, config.maxLength)
        assertNotNull(config.clsTokenId)
    }
}
