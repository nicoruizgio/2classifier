package com.screen.classifier.classifier

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

sealed interface LocalLlmStatus {
    data object NotConfigured : LocalLlmStatus
    data class ReadyToLoad(
        val modelName: String,
        val sizeBytes: Long,
    ) : LocalLlmStatus
    data class Loading(val message: String) : LocalLlmStatus
    data class Loaded(
        val modelName: String,
        val contextSize: Int,
    ) : LocalLlmStatus
    data class Error(val message: String) : LocalLlmStatus
}

typealias LocalLlmEngineLoader = (
    ggufFile: File,
    contextSize: Int,
) -> LocalLlmEngine

/**
 * Coordinates loading, unloading, and invoking the on-device [LocalLlmEngine]
 * from GGUF model artifacts managed by [LocalLlmModelStore].
 */
class LocalLlmManager(
    val modelStore: LocalLlmModelStore,
    private val defaultContextSize: Int = LocalLlmGenerationOptions.DEFAULT_CONTEXT_SIZE,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val loader: LocalLlmEngineLoader = { ggufFile, contextSize ->
        LlamaCppEngine.load(
            modelFile = ggufFile,
            contextSize = contextSize,
        )
    },
) {
    private val mutex = Mutex()
    private var activeEngine: LocalLlmEngine? = null
    private var loadedModelPath: String? = null
    private var loadedModelLastModified: Long = -1L
    private var loadedModelSizeBytes: Long = -1L

    private val _status = MutableStateFlow<LocalLlmStatus>(initialStatus(modelStore.snapshot.value))
    val status: StateFlow<LocalLlmStatus> = _status.asStateFlow()

    val currentModelName: String?
        get() = when (val currentStatus = status.value) {
            is LocalLlmStatus.Loaded -> currentStatus.modelName
            is LocalLlmStatus.ReadyToLoad -> currentStatus.modelName
            else -> modelStore.snapshot.value.ggufModel?.name
        }

    suspend fun refreshStorage() {
        mutex.withLock {
            val snapshot = withContext(ioDispatcher) { modelStore.refresh() }
            if (activeEngine != null) {
                val gguf = snapshot.ggufModel
                val stillMatches = gguf != null &&
                    gguf.file.absolutePath == loadedModelPath &&
                    gguf.sizeBytes == loadedModelSizeBytes &&
                    gguf.file.lastModified() == loadedModelLastModified
                if (!stillMatches) {
                    closeActiveUnlocked()
                    _status.value = initialStatus(snapshot)
                }
            } else {
                _status.value = initialStatus(snapshot)
            }
        }
    }

    suspend fun loadModel(): Result<Unit> = mutex.withLock {
        loadModelUnlocked()
    }

    suspend fun ensureModelLoaded(): Result<LocalLlmStatus.Loaded> = mutex.withLock {
        val existing = activeEngine
        if (existing != null) {
            return@withLock Result.success(
                LocalLlmStatus.Loaded(
                    modelName = existing.modelName,
                    contextSize = existing.contextSize,
                ),
            )
        }
        val loadResult = loadModelUnlocked()
        if (loadResult.isFailure) {
            Result.failure(
                loadResult.exceptionOrNull()
                    ?: IllegalStateException("Failed to load local LLM model."),
            )
        } else {
            val loaded = activeEngine!!
            Result.success(
                LocalLlmStatus.Loaded(
                    modelName = loaded.modelName,
                    contextSize = loaded.contextSize,
                ),
            )
        }
    }

    suspend fun unloadModel() {
        mutex.withLock {
            closeActiveUnlocked()
            _status.value = initialStatus(modelStore.snapshot.value)
        }
    }

    suspend fun generate(
        input: LocalLlmPromptInput,
        gbnfGrammar: String? = null,
        options: LocalLlmGenerationOptions = LocalLlmGenerationOptions(contextSize = defaultContextSize),
    ): LocalLlmGenerationResult {
        val engine = mutex.withLock {
            if (activeEngine == null) {
                val loadResult = loadModelUnlocked()
                if (loadResult.isFailure) {
                    val err = loadResult.exceptionOrNull()
                    return LocalLlmGenerationResult.Failure(
                        errorMessage = err?.message ?: "Failed to load local LLM model.",
                        cause = err,
                    )
                }
            }
            activeEngine!!
        }

        return try {
            engine.generate(
                input = input,
                gbnfGrammar = gbnfGrammar,
                options = options,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            LocalLlmGenerationResult.Failure(
                errorMessage = t.message ?: t.javaClass.simpleName,
                cause = t,
            )
        }
    }

    suspend fun generate(
        prompt: String,
        gbnfGrammar: String? = null,
        options: LocalLlmGenerationOptions = LocalLlmGenerationOptions(contextSize = defaultContextSize),
    ): LocalLlmGenerationResult = generate(
        input = LocalLlmPromptInput(promptPrefix = prompt),
        gbnfGrammar = gbnfGrammar,
        options = options,
    )

    private suspend fun loadModelUnlocked(): Result<Unit> {
        val snapshot = withContext(ioDispatcher) { modelStore.refresh() }
        val gguf = snapshot.ggufModel
        if (gguf == null) {
            closeActiveUnlocked()
            _status.value = LocalLlmStatus.NotConfigured
            return Result.failure(
                IllegalStateException("Import a .gguf local LLM model file first."),
            )
        }

        closeActiveUnlocked()
        _status.value = LocalLlmStatus.Loading("Loading ${gguf.name}...")

        return try {
            val engine = withContext(ioDispatcher) {
                // Assign here: when cancelled, withContext drops its result, and nothing could close it.
                loader(gguf.file, defaultContextSize).also { activeEngine = it }
            }
            loadedModelPath = gguf.file.absolutePath
            loadedModelLastModified = gguf.file.lastModified()
            loadedModelSizeBytes = gguf.sizeBytes
            _status.value = LocalLlmStatus.Loaded(
                modelName = engine.modelName,
                contextSize = engine.contextSize,
            )
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            closeActiveUnlocked()
            _status.value = initialStatus(modelStore.snapshot.value)
            throw cancelled
        } catch (t: Throwable) {
            closeActiveUnlocked()
            val message = t.message ?: t.javaClass.simpleName
            _status.value = LocalLlmStatus.Error("Failed to load local LLM: $message")
            Result.failure(t)
        }
    }

    private fun closeActiveUnlocked() {
        runCatching { activeEngine?.close() }
        activeEngine = null
        loadedModelPath = null
        loadedModelLastModified = -1L
        loadedModelSizeBytes = -1L
    }

    private fun initialStatus(snapshot: LocalLlmStorageSnapshot): LocalLlmStatus {
        val gguf = snapshot.ggufModel
        return if (gguf != null) {
            LocalLlmStatus.ReadyToLoad(
                modelName = gguf.name,
                sizeBytes = gguf.sizeBytes,
            )
        } else {
            LocalLlmStatus.NotConfigured
        }
    }
}
