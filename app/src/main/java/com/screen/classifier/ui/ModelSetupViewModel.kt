package com.screen.classifier.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.screen.classifier.classifier.ClassifierManager
import com.screen.classifier.classifier.ClassifierStatus
import com.screen.classifier.classifier.ModelStorageSnapshot
import com.screen.classifier.classifier.ZeroShotClassificationResult
import com.screen.classifier.classifier.ZeroShotClassifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ModelSetupUiState(
    val storage: ModelStorageSnapshot = ModelStorageSnapshot(""),
    val classifierStatus: ClassifierStatus = ClassifierStatus.NotConfigured,
    val isImporting: Boolean = false,
    val importMessage: String? = null,
    val testText: String = "",
    val candidateLabelsText: String = DEFAULT_CANDIDATE_LABELS,
    val hypothesisTemplate: String = ZeroShotClassifier.DEFAULT_HYPOTHESIS_TEMPLATE,
    val isRunningTest: Boolean = false,
    val lastResult: ZeroShotClassificationResult? = null,
    val lastInferenceDurationMs: Long? = null,
    val errorMessage: String? = null,
) {
    companion object {
        const val DEFAULT_CANDIDATE_LABELS = "politics, sports, entertainment"
    }
}

private data class TestInteractionState(
    val isImporting: Boolean = false,
    val importMessage: String? = null,
    val testText: String = "",
    val candidateLabelsText: String = ModelSetupUiState.DEFAULT_CANDIDATE_LABELS,
    val hypothesisTemplate: String = ZeroShotClassifier.DEFAULT_HYPOTHESIS_TEMPLATE,
    val isRunningTest: Boolean = false,
    val lastResult: ZeroShotClassificationResult? = null,
    val lastInferenceDurationMs: Long? = null,
    val errorMessage: String? = null,
)

class ModelSetupViewModel(
    private val classifierManager: ClassifierManager,
) : ViewModel() {

    private val interaction = MutableStateFlow(TestInteractionState())

    val uiState: StateFlow<ModelSetupUiState> = combine(
        classifierManager.modelStore.snapshot,
        classifierManager.status,
        interaction,
    ) { storage, status, ui ->
        ModelSetupUiState(
            storage = storage,
            classifierStatus = status,
            isImporting = ui.isImporting,
            importMessage = ui.importMessage,
            testText = ui.testText,
            candidateLabelsText = ui.candidateLabelsText,
            hypothesisTemplate = ui.hypothesisTemplate,
            isRunningTest = ui.isRunningTest,
            lastResult = ui.lastResult,
            lastInferenceDurationMs = ui.lastInferenceDurationMs,
            errorMessage = ui.errorMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = ModelSetupUiState(
            storage = classifierManager.modelStore.snapshot.value,
            classifierStatus = classifierManager.status.value,
        ),
    )

    fun refresh() {
        viewModelScope.launch {
            classifierManager.refreshStorage()
        }
    }

    fun importOnnxModel(context: Context, uri: Uri) {
        val appContext = context.applicationContext
        runImport("Importing ONNX model...") {
            classifierManager.modelStore.importOnnxModel(appContext, uri)
        }
    }

    fun importTokenizer(context: Context, uri: Uri) {
        val appContext = context.applicationContext
        runImport("Importing SentencePiece tokenizer...") {
            classifierManager.modelStore.importTokenizer(appContext, uri)
        }
    }

    fun importConfig(context: Context, uri: Uri) {
        val appContext = context.applicationContext
        runImport("Importing model config...") {
            classifierManager.modelStore.importConfig(appContext, uri)
        }
    }

    private fun runImport(
        progressMessage: String,
        action: () -> Unit,
    ) {
        viewModelScope.launch {
            interaction.update {
                it.copy(
                    isImporting = true,
                    importMessage = progressMessage,
                    errorMessage = null,
                )
            }
            val result = runCatching {
                classifierManager.unloadModel()
                withContext(Dispatchers.IO) { action() }
                classifierManager.refreshStorage()
            }
            interaction.update { current ->
                current.copy(
                    isImporting = false,
                    importMessage = null,
                    errorMessage = result.exceptionOrNull()?.let { err ->
                        err.message ?: "Import failed (${err.javaClass.simpleName})"
                    },
                )
            }
        }
    }

    fun loadModel() {
        viewModelScope.launch {
            interaction.update { it.copy(errorMessage = null) }
            val result = classifierManager.loadModel()
            result.exceptionOrNull()?.let { err ->
                interaction.update {
                    it.copy(errorMessage = err.message ?: "Failed to load model.")
                }
            }
        }
    }

    fun unloadModel() {
        viewModelScope.launch {
            classifierManager.unloadModel()
        }
    }

    fun clearModelFiles() {
        viewModelScope.launch {
            classifierManager.unloadModel()
            withContext(Dispatchers.IO) {
                classifierManager.modelStore.clearAll()
            }
            classifierManager.refreshStorage()
            interaction.update {
                it.copy(
                    lastResult = null,
                    lastInferenceDurationMs = null,
                    errorMessage = null,
                )
            }
        }
    }

    fun updateTestText(text: String) {
        interaction.update { it.copy(testText = text, errorMessage = null) }
    }

    fun updateCandidateLabels(labelsText: String) {
        interaction.update { it.copy(candidateLabelsText = labelsText, errorMessage = null) }
    }

    fun updateHypothesisTemplate(template: String) {
        interaction.update { it.copy(hypothesisTemplate = template, errorMessage = null) }
    }

    fun runTestClassification() {
        val current = interaction.value
        val text = current.testText.trim()
        val labels = parseCandidateLabels(current.candidateLabelsText)
        val template = current.hypothesisTemplate.trim()
            .ifEmpty { ZeroShotClassifier.DEFAULT_HYPOTHESIS_TEMPLATE }

        if (text.isEmpty()) {
            interaction.update { it.copy(errorMessage = "Enter text to classify.") }
            return
        }
        if (labels.isEmpty()) {
            interaction.update { it.copy(errorMessage = "Enter at least one candidate label.") }
            return
        }

        viewModelScope.launch {
            interaction.update {
                it.copy(
                    isRunningTest = true,
                    errorMessage = null,
                )
            }
            val startMs = System.currentTimeMillis()
            val result = classifierManager.classify(
                text = text,
                candidateLabels = labels,
                hypothesisTemplate = template,
            )
            val elapsedMs = System.currentTimeMillis() - startMs

            interaction.update { state ->
                result.fold(
                    onSuccess = { classification ->
                        state.copy(
                            isRunningTest = false,
                            lastResult = classification,
                            lastInferenceDurationMs = elapsedMs,
                            errorMessage = null,
                        )
                    },
                    onFailure = { err ->
                        state.copy(
                            isRunningTest = false,
                            errorMessage = err.message ?: "Classification failed (${err.javaClass.simpleName})",
                        )
                    },
                )
            }
        }
    }

    class Factory(
        private val classifierManager: ClassifierManager,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(ModelSetupViewModel::class.java)) {
                "Unknown ViewModel class: ${modelClass.name}"
            }
            return ModelSetupViewModel(classifierManager) as T
        }
    }

    companion object {
        internal fun parseCandidateLabels(raw: String): List<String> =
            raw.split(',', '\n')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
    }
}
