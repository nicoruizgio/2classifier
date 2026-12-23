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

sealed interface ClassifierStatus {
    data object NotConfigured : ClassifierStatus
    data class ReadyToLoad(
        val onnxModelName: String,
        val tokenizerName: String,
    ) : ClassifierStatus
    data class Loading(val message: String) : ClassifierStatus
    data class Loaded(
        val modelId: String,
        val onnxModelName: String,
        val tokenizerName: String,
    ) : ClassifierStatus
    data class Error(val message: String) : ClassifierStatus
}

data class LoadedClassifierHandle(
    val classifier: ZeroShotClassifier,
    val modelId: String,
)

typealias ClassifierLoader = (
    onnxFile: File,
    tokenizerFile: File,
    configFile: File?,
) -> LoadedClassifierHandle

/**
 * Coordinates loading, unloading, and invoking the on-device [ZeroShotClassifier]
 * from artifacts managed by [LocalModelStore].
 */
class ClassifierManager(
    val modelStore: LocalModelStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val loader: ClassifierLoader = { onnxFile, tokenizerFile, configFile ->
        val instance = OnnxZeroShotClassifier.load(
            onnxModelFile = onnxFile,
            tokenizerFile = tokenizerFile,
            configFile = configFile,
        )
        LoadedClassifierHandle(
            classifier = instance,
            modelId = instance.config.modelId,
        )
    },
) {
    private val mutex = Mutex()
    private var activeClassifier: ZeroShotClassifier? = null
    private var loadedOnnxPath: String? = null
    private var loadedTokenizerPath: String? = null

    private val _status = MutableStateFlow<ClassifierStatus>(initialStatus(modelStore.snapshot.value))
    val status: StateFlow<ClassifierStatus> = _status.asStateFlow()

    suspend fun refreshStorage() {
        mutex.withLock {
            val snapshot = withContext(ioDispatcher) { modelStore.refresh() }
            if (activeClassifier != null) {
                val stillMatches = snapshot.onnxModel?.file?.absolutePath == loadedOnnxPath &&
                    snapshot.tokenizer?.file?.absolutePath == loadedTokenizerPath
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

    suspend fun unloadModel() {
        mutex.withLock {
            closeActiveUnlocked()
            _status.value = initialStatus(modelStore.snapshot.value)
        }
    }

    suspend fun classify(
        text: String,
        candidateLabels: List<String>,
        hypothesisTemplate: String = ZeroShotClassifier.DEFAULT_HYPOTHESIS_TEMPLATE,
    ): Result<ZeroShotClassificationResult> {
        val classifier = mutex.withLock {
            if (activeClassifier == null) {
                val loadResult = loadModelUnlocked()
                if (loadResult.isFailure) {
                    return Result.failure(loadResult.exceptionOrNull()!!)
                }
            }
            activeClassifier!!
        }

        return runCatchingCancellable {
            classifier.classify(
                text = text,
                candidateLabels = candidateLabels,
                hypothesisTemplate = hypothesisTemplate,
            )
        }
    }

    private suspend fun loadModelUnlocked(): Result<Unit> {
        val snapshot = withContext(ioDispatcher) { modelStore.refresh() }
        val onnx = snapshot.onnxModel
        val tokenizer = snapshot.tokenizer
        if (onnx == null || tokenizer == null) {
            closeActiveUnlocked()
            _status.value = ClassifierStatus.NotConfigured
            return Result.failure(
                IllegalStateException("Import both an .onnx model and a SentencePiece .model tokenizer first."),
            )
        }

        closeActiveUnlocked()
        _status.value = ClassifierStatus.Loading("Loading ${onnx.name} and ${tokenizer.name}...")

        return try {
            val modelId = withContext(ioDispatcher) {
                val handle = loader(onnx.file, tokenizer.file, snapshot.config?.file)
                // Assign here: when cancelled, withContext drops its result, and nothing could close it.
                activeClassifier = handle.classifier
                handle.modelId
            }
            loadedOnnxPath = onnx.file.absolutePath
            loadedTokenizerPath = tokenizer.file.absolutePath
            _status.value = ClassifierStatus.Loaded(
                modelId = modelId,
                onnxModelName = onnx.name,
                tokenizerName = tokenizer.name,
            )
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            closeActiveUnlocked()
            _status.value = initialStatus(modelStore.snapshot.value)
            throw cancelled
        } catch (t: Throwable) {
            closeActiveUnlocked()
            val message = t.message ?: t.javaClass.simpleName
            _status.value = ClassifierStatus.Error("Failed to load model: $message")
            Result.failure(t)
        }
    }

    private fun closeActiveUnlocked() {
        runCatching { activeClassifier?.close() }
        activeClassifier = null
        loadedOnnxPath = null
        loadedTokenizerPath = null
    }

    private fun initialStatus(snapshot: ModelStorageSnapshot): ClassifierStatus =
        if (snapshot.isComplete) {
            ClassifierStatus.ReadyToLoad(
                onnxModelName = snapshot.onnxModel!!.name,
                tokenizerName = snapshot.tokenizer!!.name,
            )
        } else {
            ClassifierStatus.NotConfigured
        }
}
