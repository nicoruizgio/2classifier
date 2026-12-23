package com.screen.classifier.classifier

import com.screen.classifier.coroutines.runCatchingCancellable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

internal interface LlamaCppNativeBridge {
    /** The decision type in the metadata of a GGUF file. Null if the file is not a decision model. */
    fun readDecisionType(modelPath: String): String?

    fun loadModel(modelPath: String, contextSize: Int, threads: Int): Long

    /** Cores the process may run on now. Android allows fewer while the app is in the background. */
    fun allowedCores(): Int

    /** Sets the threads used by later calls on [handle]. Must not run during another call on it. */
    fun setThreadCount(handle: Long, threads: Int)

    fun freeModel(handle: Long)
    fun countTokens(handle: Long, text: String, addSpecial: Boolean): Int
    fun generate(
        handle: Long,
        promptPrefix: String,
        unitSuffix: String,
        gbnfGrammar: String?,
        maxTokens: Int,
        temperature: Float,
    ): String?

    /** The number of tokens [decide] would read for [prompt]. */
    fun countPromptTokens(handle: Long, prompt: String): Int

    /**
     * The probability of each of [options] as the answer to [prompt], in the same order. Null if it failed.
     * Only for decision models, which read the whole prompt at once.
     */
    fun decide(handle: Long, prompt: String, options: List<String>): FloatArray?

    /** While set, a running or later [generate] or [decide] stops early and returns null. Callable from any thread. */
    fun setAbortRequested(handle: Long, requested: Boolean)

    fun getLastError(handle: Long): String?
    fun getLastReusedPrefixTokens(handle: Long): Int
}

internal object JniLlamaCppBridge : LlamaCppNativeBridge {
    private const val NATIVE_LIB_NAME = "llama_classifier_jni"

    @Volatile
    private var libraryLoaded = false

    fun ensureLoaded() {
        if (!libraryLoaded) {
            synchronized(this) {
                if (!libraryLoaded) {
                    System.loadLibrary(NATIVE_LIB_NAME)
                    libraryLoaded = true
                }
            }
        }
    }

    fun isAvailable(): Boolean = runCatching {
        ensureLoaded()
        true
    }.getOrDefault(false)

    override fun readDecisionType(modelPath: String): String? {
        ensureLoaded()
        return nativeReadDecisionType(modelPath)
    }

    override fun loadModel(modelPath: String, contextSize: Int, threads: Int): Long {
        ensureLoaded()
        return nativeLoadModel(modelPath, contextSize, threads)
    }

    override fun allowedCores(): Int {
        ensureLoaded()
        return nativeAllowedCores()
    }

    override fun setThreadCount(handle: Long, threads: Int) = nativeSetThreadCount(handle, threads)

    override fun freeModel(handle: Long) {
        if (handle != 0L) {
            nativeFreeModel(handle)
        }
    }

    override fun countTokens(handle: Long, text: String, addSpecial: Boolean): Int =
        nativeCountTokens(handle, text, addSpecial)

    override fun generate(
        handle: Long,
        promptPrefix: String,
        unitSuffix: String,
        gbnfGrammar: String?,
        maxTokens: Int,
        temperature: Float,
    ): String? = nativeGenerate(
        handle = handle,
        promptPrefix = promptPrefix,
        unitSuffix = unitSuffix,
        gbnfGrammar = gbnfGrammar,
        maxTokens = maxTokens,
        temperature = temperature,
    )

    override fun countPromptTokens(handle: Long, prompt: String): Int =
        nativeCountPromptTokens(handle, prompt.encodeToByteArray())

    override fun decide(handle: Long, prompt: String, options: List<String>): FloatArray? =
        nativeDecide(handle, prompt.encodeToByteArray(), options.map { it.encodeToByteArray() }.toTypedArray())

    override fun setAbortRequested(handle: Long, requested: Boolean) =
        nativeSetAbortRequested(handle, requested)

    override fun getLastError(handle: Long): String? = nativeGetLastError(handle)

    override fun getLastReusedPrefixTokens(handle: Long): Int = nativeGetLastReusedPrefixTokens(handle)

    private external fun nativeReadDecisionType(modelPath: String): String?
    private external fun nativeLoadModel(modelPath: String, contextSize: Int, threads: Int): Long
    private external fun nativeAllowedCores(): Int
    private external fun nativeSetThreadCount(handle: Long, threads: Int)
    private external fun nativeFreeModel(handle: Long)
    private external fun nativeCountTokens(handle: Long, text: String, addSpecial: Boolean): Int
    private external fun nativeGenerate(
        handle: Long,
        promptPrefix: String,
        unitSuffix: String,
        gbnfGrammar: String?,
        maxTokens: Int,
        temperature: Float,
    ): String?

    private external fun nativeCountPromptTokens(handle: Long, promptUtf8: ByteArray): Int

    /** Takes UTF-8 bytes, because JNI writes an emoji in a string as two surrogates, which are other tokens. */
    private external fun nativeDecide(handle: Long, promptUtf8: ByteArray, optionsUtf8: Array<ByteArray>): FloatArray?

    private external fun nativeSetAbortRequested(handle: Long, requested: Boolean)
    private external fun nativeGetLastError(handle: Long): String?
    private external fun nativeGetLastReusedPrefixTokens(handle: Long): Int
}

/**
 * On-device `llama.cpp` JNI implementation of [LocalLlmEngine].
 *
 * Guarantees:
 * - Thread-safe serialized inference guarded by a [Mutex] on [inferenceDispatcher].
 * - Safe context-budget truncation via native tokenization before inference.
 * - The model kind read from the model file. A decision model of an unknown type fails to load.
 * - KV-cache prompt-prefix reuse across sequential [generate] calls sharing the same `promptPrefix`.
 * - Deterministic greedy decoding (`temperature = 0.0f`) and GBNF grammar-constrained sampling.
 * - Thread count set before each unit from the cores the process may use at that moment.
 * - Cancelling the calling coroutine aborts native inference instead of waiting for it to finish.
 * - Clean, idempotent native resource release via [close].
 */
class LlamaCppEngine private constructor(
    private val handle: Long,
    override val modelName: String,
    override val contextSize: Int,
    override val kind: LocalLlmModelKind,
    private val bridge: LlamaCppNativeBridge,
    private val inferenceDispatcher: CoroutineDispatcher,
) : LocalLlmEngine {

    private val inferenceMutex = Mutex()
    private val handleLock = Any()
    @Volatile
    private var isClosed = false
    private var activeNativeCalls = 0
    private var nativeFreed = false

    override suspend fun generate(
        input: LocalLlmPromptInput,
        gbnfGrammar: String?,
        options: LocalLlmGenerationOptions,
    ): LocalLlmGenerationResult = runCatchingCancellable {
        check(kind == LocalLlmModelKind.GENERATIVE) { "$modelName is a decision model. It cannot generate text." }
        classifyingUnit { generateNative(input, gbnfGrammar, options) }
    }.getOrElse { LocalLlmGenerationResult.Failure(it.message ?: it.javaClass.simpleName, it) }

    override suspend fun decide(input: LocalLlmPromptInput, options: List<String>): LocalLlmDecisionResult =
        runCatchingCancellable {
            check(kind == LocalLlmModelKind.DECISION) { "$modelName is not a decision model." }
            classifyingUnit { decideNative(input, options) }
        }.getOrElse { LocalLlmDecisionResult.Failure(it.message ?: it.javaClass.simpleName, it) }

    private fun generateNative(
        input: LocalLlmPromptInput,
        gbnfGrammar: String?,
        options: LocalLlmGenerationOptions,
    ): LocalLlmGenerationResult {
        val effectiveContextSize = minOf(contextSize, options.contextSize)
        val promptBudget = LocalLlmContextTruncator.computePromptTokenBudget(
            contextSize = effectiveContextSize,
            maxOutputTokens = options.maxTokens,
        )

        val truncated = LocalLlmContextTruncator.truncate(
            input = input,
            maxPromptTokens = promptBudget,
            tokenCounter = { text ->
                if (text.isEmpty()) 0 else bridge.countTokens(handle, text, addSpecial = false)
            },
        )

        val rawOutput = bridge.generate(
            handle = handle,
            promptPrefix = truncated.promptPrefix,
            unitSuffix = truncated.unitSuffix + truncated.trailingCue,
            gbnfGrammar = gbnfGrammar?.takeIf { it.isNotBlank() },
            maxTokens = options.maxTokens,
            temperature = options.temperature,
        ) ?: return LocalLlmGenerationResult.Failure(
            bridge.getLastError(handle) ?: "Native llama.cpp generation failed without an error message.",
        )
        return LocalLlmGenerationResult.Success(
            rawOutput = rawOutput,
            truncated = truncated.wasTruncated,
            reusedPrefixTokens = bridge.getLastReusedPrefixTokens(handle).coerceAtLeast(0),
        )
    }

    private fun decideNative(input: LocalLlmPromptInput, options: List<String>): LocalLlmDecisionResult {
        val countTokens = { prompt: String -> bridge.countPromptTokens(handle, prompt) }
        val fitting = LocalLlmContextTruncator.truncateUnitText(input, contextSize, countTokens)
            ?: return LocalLlmDecisionResult.Failure(
                "The instructions and class labels are too long: they need " +
                    "${countTokens(input.promptPrefix + input.trailingCue)} of the $contextSize tokens the model " +
                    "can read, which leaves no room for the text.",
            )
        val probabilities = bridge.decide(handle, fitting.fullPrompt, options)
            ?: return LocalLlmDecisionResult.Failure(
                bridge.getLastError(handle) ?: "The native llama.cpp decision failed without an error message.",
            )
        return LocalLlmDecisionResult.Success(probabilities.toList(), fitting.wasTruncated)
    }

    /**
     * Runs the native calls for one unit: one unit at a time, with the thread count for this moment.
     * [close] frees the model only after [block] returns, and cancelling the caller aborts it.
     */
    private suspend fun <T> classifyingUnit(block: () -> T): T = withContext(inferenceDispatcher) {
        inferenceMutex.withLock {
            synchronized(handleLock) {
                check(!isClosed) { "Local LLM engine is closed." }
                activeNativeCalls += 1
                bridge.setAbortRequested(handle, false)
            }

            var isRunning = true
            val abortOnCancel = launch(start = CoroutineStart.UNDISPATCHED) {
                suspendCancellableCoroutine<Unit> { continuation ->
                    // Runs on the cancelling thread, as this one is blocked in native code.
                    continuation.invokeOnCancellation {
                        synchronized(handleLock) {
                            if (isRunning) bridge.setAbortRequested(handle, true)
                        }
                    }
                }
            }

            try {
                applyThreadCount()
                // An aborted call fails, which must not be recorded as an inference error.
                block().also { ensureActive() }
            } finally {
                val shouldFree = synchronized(handleLock) {
                    isRunning = false
                    activeNativeCalls -= 1
                    if (isClosed && activeNativeCalls == 0 && !nativeFreed) {
                        nativeFreed = true
                        true
                    } else {
                        false
                    }
                }
                abortOnCancel.cancel()
                if (shouldFree) {
                    bridge.freeModel(handle)
                }
            }
        }
    }

    /** Call before each unit, during an active native call: Android can change the allowed cores between units. */
    private fun applyThreadCount() {
        bridge.setThreadCount(handle, threadCountFor(bridge.allowedCores()))
    }

    override fun close() {
        val shouldFree = synchronized(handleLock) {
            if (isClosed) {
                false
            } else {
                isClosed = true
                if (activeNativeCalls == 0 && !nativeFreed) {
                    nativeFreed = true
                    true
                } else {
                    false
                }
            }
        }
        if (shouldFree) {
            bridge.freeModel(handle)
        }
    }

    companion object {
        private const val MAX_THREADS = 6

        private fun threadCountFor(allowedCores: Int): Int = allowedCores.coerceIn(1, MAX_THREADS)

        /** The type of d1-2B, the only decision model whose prompt and answer this app knows. */
        private const val SUPPORTED_DECISION_TYPE = "lfm3-d1"

        private fun kindFor(decisionType: String?, modelName: String): LocalLlmModelKind = when (decisionType) {
            null -> LocalLlmModelKind.GENERATIVE
            SUPPORTED_DECISION_TYPE -> LocalLlmModelKind.DECISION
            else -> error(
                "$modelName is a decision model of type '$decisionType', which this app does not support. " +
                    "It supports '$SUPPORTED_DECISION_TYPE' (d1-2B) and chat-style models.",
            )
        }

        fun isNativeLibraryAvailable(): Boolean = JniLlamaCppBridge.isAvailable()

        fun load(
            modelFile: File,
            contextSize: Int = LocalLlmGenerationOptions.DEFAULT_CONTEXT_SIZE,
            inferenceDispatcher: CoroutineDispatcher = Dispatchers.Default,
        ): LlamaCppEngine = load(modelFile, contextSize, inferenceDispatcher, JniLlamaCppBridge)

        internal fun load(
            modelFile: File,
            contextSize: Int,
            inferenceDispatcher: CoroutineDispatcher,
            bridge: LlamaCppNativeBridge,
        ): LlamaCppEngine {
            require(modelFile.exists() && modelFile.isFile) {
                "GGUF model file not found: ${modelFile.absolutePath}"
            }
            require(contextSize >= LocalLlmGenerationOptions.MIN_CONTEXT_SIZE) {
                "contextSize must be at least ${LocalLlmGenerationOptions.MIN_CONTEXT_SIZE}."
            }

            val kind = kindFor(bridge.readDecisionType(modelFile.absolutePath), modelFile.name)
            val handle = bridge.loadModel(
                modelPath = modelFile.absolutePath,
                contextSize = contextSize,
                threads = threadCountFor(bridge.allowedCores()),
            )
            check(handle != 0L) {
                "Failed to load GGUF model via llama.cpp: ${modelFile.name}"
            }

            return LlamaCppEngine(
                handle = handle,
                modelName = modelFile.name,
                contextSize = contextSize,
                kind = kind,
                bridge = bridge,
                inferenceDispatcher = inferenceDispatcher,
            )
        }

        internal fun createForTesting(
            handle: Long,
            modelName: String,
            contextSize: Int,
            bridge: LlamaCppNativeBridge,
            inferenceDispatcher: CoroutineDispatcher = Dispatchers.Default,
        ): LlamaCppEngine = LlamaCppEngine(
            handle = handle,
            modelName = modelName,
            contextSize = contextSize,
            kind = LocalLlmModelKind.GENERATIVE,
            bridge = bridge,
            inferenceDispatcher = inferenceDispatcher,
        )
    }
}
