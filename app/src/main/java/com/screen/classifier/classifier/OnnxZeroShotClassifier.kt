package com.screen.classifier.classifier

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.LongBuffer
import kotlin.math.exp

/**
 * Strictly on-device zero-shot NLI classifier backed by ONNX Runtime and [SentencePieceTokenizer].
 * Performs zero network calls during model loading or inference.
 */
class OnnxZeroShotClassifier private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
    private val tokenizer: SentencePieceTokenizer,
    val config: ModelConfig,
    private val inferenceDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ZeroShotClassifier {

    private val mutex = Mutex()
    private val sessionLock = Any()
    private var closed = false
    private var classifying = false

    override suspend fun classify(
        text: String,
        candidateLabels: List<String>,
        hypothesisTemplate: String,
    ): ZeroShotClassificationResult {
        val cleanedLabels = candidateLabels.map { it.trim() }.filter { it.isNotEmpty() }
        require(cleanedLabels.isNotEmpty()) { "At least one non-blank candidate label is required." }

        return withContext(inferenceDispatcher) {
            mutex.withLock {
                synchronized(sessionLock) {
                    check(!closed) { "OnnxZeroShotClassifier has been closed." }
                    classifying = true
                }

                val scores = try {
                    cleanedLabels.map { label ->
                        val hypothesis = formatHypothesis(hypothesisTemplate, label)
                        val encoded = tokenizer.encodePair(
                            premise = text,
                            hypothesis = hypothesis,
                            maxLength = config.maxLength,
                        )
                        val logits = runInference(encoded)
                        val probability = computeEntailmentProbability(
                            logits = logits,
                            entailmentId = config.entailmentId,
                            contradictionId = config.contradictionId,
                        )
                        LabelScore(label = label, probability = probability)
                    }
                } finally {
                    val closeNow = synchronized(sessionLock) {
                        classifying = false
                        closed
                    }
                    if (closeNow) session.close()
                }

                ZeroShotClassificationResult(
                    text = text,
                    hypothesisTemplate = hypothesisTemplate,
                    scores = scores,
                )
            }
        }
    }

    private fun runInference(encoded: EncodedPair): FloatArray {
        val shape = longArrayOf(1L, encoded.inputIds.size.toLong())
        val inputNames = session.inputNames

        val inputs = LinkedHashMap<String, OnnxTensor>(3)
        try {
            val inputIdsTensor = OnnxTensor.createTensor(
                env,
                LongBuffer.wrap(encoded.inputIds),
                shape,
            )
            inputs["input_ids"] = inputIdsTensor

            if ("attention_mask" in inputNames) {
                inputs["attention_mask"] = OnnxTensor.createTensor(
                    env,
                    LongBuffer.wrap(encoded.attentionMask),
                    shape,
                )
            }
            if ("token_type_ids" in inputNames) {
                inputs["token_type_ids"] = OnnxTensor.createTensor(
                    env,
                    LongBuffer.wrap(LongArray(encoded.inputIds.size)),
                    shape,
                )
            }

            session.run(inputs).use { result ->
                val rawOutput = result[0].value
                return when (rawOutput) {
                    is Array<*> -> (rawOutput[0] as FloatArray).copyOf()
                    is FloatArray -> rawOutput.copyOf()
                    else -> error("Unexpected ONNX logits output type: ${rawOutput?.javaClass}")
                }
            }
        } finally {
            inputs.values.forEach { it.close() }
        }
    }

    /** Never waits: if a classification is running, it closes the session when it finishes. */
    override fun close() {
        val closeNow = synchronized(sessionLock) {
            val firstClose = !closed
            closed = true
            firstClose && !classifying
        }
        if (closeNow) session.close()
    }

    companion object {
        fun load(
            onnxModelFile: File,
            tokenizerFile: File,
            configFile: File? = null,
            inferenceDispatcher: CoroutineDispatcher = Dispatchers.Default,
        ): OnnxZeroShotClassifier {
            require(onnxModelFile.exists() && onnxModelFile.isFile) {
                "ONNX model file not found: ${onnxModelFile.absolutePath}"
            }
            require(tokenizerFile.exists() && tokenizerFile.isFile) {
                "SentencePiece tokenizer file not found: ${tokenizerFile.absolutePath}"
            }

            val config = ModelConfig.fromFileOrDefault(configFile)
            val tokenizer = SentencePieceTokenizer.fromFile(tokenizerFile, config)
            val env = OrtEnvironment.getEnvironment()
            val sessionOptions = OrtSession.SessionOptions().apply {
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
                setIntraOpNumThreads(threads)
            }
            val session = sessionOptions.use { opts ->
                env.createSession(onnxModelFile.absolutePath, opts)
            }

            return OnnxZeroShotClassifier(
                env = env,
                session = session,
                tokenizer = tokenizer,
                config = config,
                inferenceDispatcher = inferenceDispatcher,
            )
        }

        internal fun formatHypothesis(template: String, label: String): String {
            val trimmedTemplate = template.trim()
            if (trimmedTemplate.isEmpty()) return label
            return if (trimmedTemplate.contains("{}")) {
                trimmedTemplate.replace("{}", label)
            } else {
                "$trimmedTemplate $label"
            }
        }

        /**
         * Multi-label NLI zero-shot probability: 2-way softmax over (entailment, contradiction).
         */
        internal fun computeEntailmentProbability(
            logits: FloatArray,
            entailmentId: Int,
            contradictionId: Int,
        ): Float {
            require(entailmentId in logits.indices && contradictionId in logits.indices) {
                "Logits size ${logits.size} does not contain entailmentId=$entailmentId or contradictionId=$contradictionId"
            }
            val diff = (logits[contradictionId] - logits[entailmentId]).toDouble()
            return when {
                diff > 80.0 -> 0f
                diff < -80.0 -> 1f
                else -> (1.0 / (1.0 + exp(diff))).toFloat()
            }
        }
    }
}
