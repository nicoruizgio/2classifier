package com.screen.classifier.classifier

import com.screen.classifier.coroutines.runCatchingCancellable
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
        val kind: LocalLlmModelKind,
    ) : LocalLlmStatus
    data class Error(val message: String) : LocalLlmStatus
}

/** Tells model files apart. The name is not enough, as a replacement can have the same one. */
private data class ModelFile(
    val path: String,
    val sizeBytes: Long,
    /** The import time, because an import writes a new file. */
    val lastModifiedMillis: Long,
)

/**
 * The model in one model file. It loads that file again if it was unloaded, but never uses another file:
 * once the file is replaced or removed, every question throws [LocalLlmModelChangedException].
 */
class BoundLocalLlm(
    model: LocalLlmModel,
    /** When the model file was imported. */
    val importedAtMillis: Long,
) : LocalLlmModel by model

class LocalLlmModelChangedException(modelName: String) : IllegalStateException(
    "The model file of $modelName was replaced or removed during classification. " +
        "Start again to use the current model.",
)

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
    private var loadedFile: ModelFile? = null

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
                if (snapshot.ggufModel?.toModelFile() != loadedFile) {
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

    /** The current model, loaded and bound to its file. Use one for a whole Classification Run. */
    suspend fun ensureModelLoaded(): Result<BoundLocalLlm> = mutex.withLock {
        runCatchingCancellable {
            if (activeEngine == null || currentModelFile() != loadedFile) loadModelUnlocked().getOrThrow()
            bind(activeEngine!!, loadedFile!!)
        }
    }

    suspend fun unloadModel() {
        mutex.withLock {
            closeActiveUnlocked()
            _status.value = initialStatus(modelStore.snapshot.value)
        }
    }

    private fun bind(engine: LocalLlmEngine, file: ModelFile): BoundLocalLlm {
        val name = engine.modelName
        val model = object : LocalLlmModel {
            override val modelName = name
            override val contextSize = engine.contextSize
            override val kind = engine.kind

            override suspend fun generate(
                input: LocalLlmPromptInput,
                gbnfGrammar: String?,
                options: LocalLlmGenerationOptions,
            ) = ask(name, file, { it is LocalLlmGenerationResult.Failure }) { it.generate(input, gbnfGrammar, options) }

            override suspend fun decide(input: LocalLlmPromptInput, options: List<String>) =
                ask(name, file, { it is LocalLlmDecisionResult.Failure }) { it.decide(input, options) }
        }
        return BoundLocalLlm(model, importedAtMillis = file.lastModifiedMillis)
    }

    private suspend fun <R> ask(
        modelName: String,
        file: ModelFile,
        isFailure: (R) -> Boolean,
        question: suspend (LocalLlmEngine) -> R,
    ): R {
        while (true) {
            val engine = engineFor(modelName, file)
            val answer = question(engine)
            // The engine may have been closed before it could answer. That says nothing about the text, so ask again.
            val wasClosed = isFailure(answer) && mutex.withLock { activeEngine !== engine }
            if (!wasClosed) return answer
        }
    }

    private suspend fun engineFor(modelName: String, file: ModelFile): LocalLlmEngine = mutex.withLock {
        if (currentModelFile() != file) throw LocalLlmModelChangedException(modelName)
        if (activeEngine == null || loadedFile != file) {
            val load = loadModelUnlocked()
            if (currentModelFile() != file) throw LocalLlmModelChangedException(modelName)
            load.getOrThrow()
        }
        activeEngine!!
    }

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

        val modelFile = gguf.toModelFile()
        closeActiveUnlocked()
        _status.value = LocalLlmStatus.Loading("Loading ${gguf.name}...")

        return try {
            val engine = withContext(ioDispatcher) {
                // Assign here: when cancelled, withContext drops its result, and nothing could close it.
                loader(gguf.file, defaultContextSize).also { activeEngine = it }
            }
            check(currentModelFile() == modelFile) { "The model file changed while it was loading." }
            loadedFile = modelFile
            _status.value = engine.toLoadedStatus()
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

    private suspend fun currentModelFile(): ModelFile? =
        withContext(ioDispatcher) { modelStore.refresh().ggufModel?.toModelFile() }

    private fun StoredModelFile.toModelFile() = ModelFile(file.absolutePath, sizeBytes, file.lastModified())

    private fun LocalLlmEngine.toLoadedStatus() = LocalLlmStatus.Loaded(modelName, contextSize, kind)

    private fun closeActiveUnlocked() {
        runCatching { activeEngine?.close() }
        activeEngine = null
        loadedFile = null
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
