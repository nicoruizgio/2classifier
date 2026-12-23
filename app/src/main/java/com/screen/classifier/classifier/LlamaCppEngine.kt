package com.screen.classifier.classifier

import kotlinx.coroutines.CancellationException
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

    /** While set, a running or later [generate] stops early and returns null. Callable from any thread. */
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

    override fun setAbortRequested(handle: Long, requested: Boolean) =
        nativeSetAbortRequested(handle, requested)

    override fun getLastError(handle: Long): String? = nativeGetLastError(handle)

    override fun getLastReusedPrefixTokens(handle: Long): Int = nativeGetLastReusedPrefixTokens(handle)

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
 * - KV-cache prompt-prefix reuse across sequential calls sharing the same `promptPrefix`.
 * - Deterministic greedy decoding (`temperature = 0.0f`) and GBNF grammar-constrained sampling.
 * - Thread count set before each unit from the cores the process may use at that moment.
 * - Cancelling the calling coroutine aborts native inference instead of waiting for it to finish.
 * - Clean, idempotent native resource release via [close].
 */
class LlamaCppEngine private constructor(
    private val handle: Long,
    override val modelName: String,
    override val contextSize: Int,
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
    ): LocalLlmGenerationResult {
        if (isClosed) {
            return LocalLlmGenerationResult.Failure("Local LLM engine is closed.")
        }

        return withContext(inferenceDispatcher) {
            inferenceMutex.withLock {
                val acquired = synchronized(handleLock) {
                    if (isClosed) {
                        false
                    } else {
                        activeNativeCalls += 1
                        bridge.setAbortRequested(handle, false)
                        true
                    }
                }
                if (!acquired) {
                    return@withLock LocalLlmGenerationResult.Failure("Local LLM engine is closed.")
                }

                var isGenerating = true
                val abortOnCancel = launch(start = CoroutineStart.UNDISPATCHED) {
                    suspendCancellableCoroutine<Unit> { continuation ->
                        // Runs on the cancelling thread, as this one is blocked in native code.
                        continuation.invokeOnCancellation {
                            synchronized(handleLock) {
                                if (isGenerating) bridge.setAbortRequested(handle, true)
                            }
                        }
                    }
                }

                try {
                    applyThreadCount()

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

                    val effectiveSuffix = truncated.unitSuffix + truncated.trailingCue
                    val rawOutput = bridge.generate(
                        handle = handle,
                        promptPrefix = truncated.promptPrefix,
                        unitSuffix = effectiveSuffix,
                        gbnfGrammar = gbnfGrammar?.takeIf { it.isNotBlank() },
                        maxTokens = options.maxTokens,
                        temperature = options.temperature,
                    )
                    // An aborted call returns null, which must not be recorded as an inference error.
                    ensureActive()

                    if (rawOutput == null) {
                        val nativeError = bridge.getLastError(handle)
                            ?: "Native llama.cpp generation failed without an error message."
                        LocalLlmGenerationResult.Failure(nativeError)
                    } else {
                        val reusedTokens = bridge.getLastReusedPrefixTokens(handle).coerceAtLeast(0)
                        LocalLlmGenerationResult.Success(
                            rawOutput = rawOutput,
                            truncated = truncated.wasTruncated,
                            reusedPrefixTokens = reusedTokens,
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (t: Throwable) {
                    LocalLlmGenerationResult.Failure(
                        errorMessage = t.message ?: t.javaClass.simpleName,
                        cause = t,
                    )
                } finally {
                    val shouldFree = synchronized(handleLock) {
                        isGenerating = false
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

        fun isNativeLibraryAvailable(): Boolean = JniLlamaCppBridge.isAvailable()

        fun load(
            modelFile: File,
            contextSize: Int = LocalLlmGenerationOptions.DEFAULT_CONTEXT_SIZE,
            inferenceDispatcher: CoroutineDispatcher = Dispatchers.Default,
        ): LlamaCppEngine {
            require(modelFile.exists() && modelFile.isFile) {
                "GGUF model file not found: ${modelFile.absolutePath}"
            }
            require(contextSize >= LocalLlmGenerationOptions.MIN_CONTEXT_SIZE) {
                "contextSize must be at least ${LocalLlmGenerationOptions.MIN_CONTEXT_SIZE}."
            }

            val handle = JniLlamaCppBridge.loadModel(
                modelPath = modelFile.absolutePath,
                contextSize = contextSize,
                threads = threadCountFor(JniLlamaCppBridge.allowedCores()),
            )
            check(handle != 0L) {
                "Failed to load GGUF model via llama.cpp: ${modelFile.name}"
            }

            return LlamaCppEngine(
                handle = handle,
                modelName = modelFile.name,
                contextSize = contextSize,
                bridge = JniLlamaCppBridge,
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
            bridge = bridge,
            inferenceDispatcher = inferenceDispatcher,
        )
    }
}
