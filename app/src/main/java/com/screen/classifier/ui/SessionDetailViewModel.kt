package com.screen.classifier.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.screen.classifier.classifier.ClassifierManager
import com.screen.classifier.classifier.ClassifierStatus
import com.screen.classifier.classifier.LocalLlmManager
import com.screen.classifier.classifier.LocalLlmStatus
import com.screen.classifier.classifier.LocalLlmStorageSnapshot
import com.screen.classifier.classifier.ModelConfig
import com.screen.classifier.data.ClassificationPromptRepository
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.SessionClassificationRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.domain.ClassificationPrompt
import com.screen.classifier.domain.ClassifierBackendType
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.ContentUnit
import com.screen.classifier.domain.ContentUnitLlmPrediction
import com.screen.classifier.domain.ContentUnitScore
import com.screen.classifier.domain.LlmParseStatus
import com.screen.classifier.domain.Session
import com.screen.classifier.domain.SessionClassificationDefaults
import com.screen.classifier.domain.SessionClassificationRun
import com.screen.classifier.domain.ThresholdEvaluator
import com.screen.classifier.export.SessionCsvExporter
import com.screen.classifier.export.SessionCsvSharer
import com.screen.classifier.session.SessionClassificationWorkScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface ClassificationResultFilter {
    data object All : ClassificationResultFilter
    data object PredictedPositive : ClassificationResultFilter
    data object PredictedNegative : ClassificationResultFilter
    data object InvalidOutput : ClassificationResultFilter
    data class PredictedLabel(val label: String) : ClassificationResultFilter
}

data class ClassifiedContentUnit(
    val unit: ContentUnit,
    val scores: List<ContentUnitScore>,
    val predictedLabels: List<String>,
    val llmPrediction: ContentUnitLlmPrediction? = null,
) {
    val isScored: Boolean get() = scores.isNotEmpty() || llmPrediction != null
    val isPositive: Boolean get() = predictedLabels.isNotEmpty()
    val isInvalidLlmPrediction: Boolean
        get() = llmPrediction != null && !llmPrediction.parseStatus.isValid
}

data class SessionDetailUiState(
    val session: Session? = null,
    val allUnits: List<ContentUnit> = emptyList(),
    val filteredUnits: List<ClassifiedContentUnit> = emptyList(),
    val selectedType: ContentType? = null,
    val searchQuery: String = "",
    val feedPostCount: Int = 0,
    val reelCount: Int = 0,
    val commentCount: Int = 0,
    val isModelConfigured: Boolean = false,
    val isLocalLlmConfigured: Boolean = false,
    val localLlmModelName: String? = null,
    val selectedBackend: ClassifierBackendType = ClassifierBackendType.ONNX,
    val availablePrompts: List<ClassificationPrompt> = emptyList(),
    val selectedPromptId: Long? = null,
    val latestRun: SessionClassificationRun? = null,
    val candidateLabelsText: String = SessionClassificationDefaults.DEFAULT_CANDIDATE_LABELS_TEXT,
    val confidenceThreshold: Float = SessionClassificationDefaults.DEFAULT_THRESHOLD,
    val resultFilter: ClassificationResultFilter = ClassificationResultFilter.All,
    val scoredUnitCount: Int = 0,
    val positiveUnitCount: Int = 0,
    val negativeUnitCount: Int = 0,
    val invalidUnitCount: Int = 0,
    val positiveCountsByLabel: Map<String, Int> = emptyMap(),
    val isExporting: Boolean = false,
    val exportMessage: String? = null,
    val exportError: String? = null,
    val classificationError: String? = null,
) {
    val isLatestRunLlm: Boolean
        get() = latestRun?.isLlm == true
}

private data class SessionDetailControlsState(
    val selectedType: ContentType? = null,
    val searchQuery: String = "",
    val selectedBackend: ClassifierBackendType = ClassifierBackendType.ONNX,
    val selectedPromptId: Long? = null,
    val candidateLabelsText: String = SessionClassificationDefaults.DEFAULT_CANDIDATE_LABELS_TEXT,
    val confidenceThreshold: Float = SessionClassificationDefaults.DEFAULT_THRESHOLD,
    val resultFilter: ClassificationResultFilter = ClassificationResultFilter.All,
    val isExporting: Boolean = false,
    val exportMessage: String? = null,
    val exportError: String? = null,
    val classificationError: String? = null,
)

class SessionDetailViewModel(
    private val sessionId: Long,
    sessionRepository: SessionRepository,
    contentUnitRepository: ContentUnitRepository,
    classificationRepository: SessionClassificationRepository,
    private val workScheduler: SessionClassificationWorkScheduler,
    private val classifierManager: ClassifierManager,
    private val csvExporter: SessionCsvExporter,
    private val localLlmManager: LocalLlmManager? = null,
    private val promptRepository: ClassificationPromptRepository? = null,
) : ViewModel() {

    private val controls = MutableStateFlow(SessionDetailControlsState())

    private val sessionDataFlow = combine(
        sessionRepository.observeSession(sessionId),
        contentUnitRepository.observeContentUnitsForSession(sessionId),
        classificationRepository.observeLatestRun(sessionId),
        classificationRepository.observeLatestScores(sessionId),
        classificationRepository.observeLatestLlmPredictions(sessionId),
    ) { session, units, latestRun, scores, llmPredictions ->
        SessionDataBundle(session, units, latestRun, scores, llmPredictions)
    }

    private val llmConfigFlow: Flow<SessionLlmConfigBundle> = combine(
        localLlmManager?.modelStore?.snapshot ?: flowOf(LocalLlmStorageSnapshot(modelsDirectoryPath = "")),
        promptRepository?.observePrompts() ?: flowOf(emptyList()),
    ) { llmSnapshot, prompts ->
        SessionLlmConfigBundle(llmSnapshot, prompts)
    }

    val uiState: StateFlow<SessionDetailUiState> = combine(
        sessionDataFlow,
        classifierManager.modelStore.snapshot,
        llmConfigFlow,
        controls,
    ) { bundle, storage, llmConfig, ui ->
        val (session, units, latestRun, scores, llmPredictions) = bundle
        val isLlmRun = latestRun?.isLlm == true
        val scoresByUnitId = scores.groupBy { it.contentUnitId }
        val llmPredictionsByUnitId = llmPredictions.associateBy { it.contentUnitId }
        val threshold = ui.confidenceThreshold

        val classifiedUnits = units.map { unit ->
            if (isLlmRun) {
                val pred = llmPredictionsByUnitId[unit.id]
                val predicted = if (pred != null && pred.parseStatus == LlmParseStatus.VALID && !pred.predictedLabel.isNullOrBlank()) {
                    listOf(pred.predictedLabel)
                } else {
                    emptyList()
                }
                ClassifiedContentUnit(
                    unit = unit,
                    scores = emptyList(),
                    predictedLabels = predicted,
                    llmPrediction = pred,
                )
            } else {
                val unitScores = scoresByUnitId[unit.id].orEmpty().sortedByDescending { it.probability }
                val predicted = ThresholdEvaluator.predictedLabels(unitScores, threshold)
                ClassifiedContentUnit(
                    unit = unit,
                    scores = unitScores,
                    predictedLabels = predicted,
                    llmPrediction = null,
                )
            }
        }

        val scoredUnits = classifiedUnits.filter { it.isScored }
        val invalidUnitCount = if (isLlmRun) scoredUnits.count { it.isInvalidLlmPrediction } else 0
        val negativeClassLabel = latestRun?.negativeClassLabel?.trim()?.takeIf { it.isNotEmpty() }
        val positiveUnitCount = if (isLlmRun) {
            scoredUnits.count { item ->
                !item.isInvalidLlmPrediction &&
                    item.predictedLabels.isNotEmpty() &&
                    (negativeClassLabel == null || !item.predictedLabels.first().equals(negativeClassLabel, ignoreCase = true))
            }
        } else {
            scoredUnits.count { it.isPositive }
        }
        val negativeUnitCount = if (isLlmRun) {
            scoredUnits.count { item ->
                !item.isInvalidLlmPrediction &&
                    negativeClassLabel != null &&
                    item.predictedLabels.firstOrNull()?.equals(negativeClassLabel, ignoreCase = true) == true
            }
        } else {
            scoredUnits.count { !it.isPositive }
        }

        val runLabels = latestRun?.effectiveLabels.orEmpty()
        val positiveCountsByLabel = runLabels.associateWith { label ->
            scoredUnits.count { item ->
                item.predictedLabels.any { it.equals(label, ignoreCase = true) }
            }
        }

        val effectiveResultFilter = when (ui.resultFilter) {
            is ClassificationResultFilter.PredictedLabel -> {
                if (runLabels.none { it.equals(ui.resultFilter.label, ignoreCase = true) }) {
                    ClassificationResultFilter.All
                } else {
                    ui.resultFilter
                }
            }
            ClassificationResultFilter.InvalidOutput -> {
                if (isLlmRun) ui.resultFilter else ClassificationResultFilter.All
            }
            else -> ui.resultFilter
        }

        val trimmedQuery = ui.searchQuery.trim()
        val filtered = classifiedUnits.filter { item ->
            val unit = item.unit
            val matchesType = ui.selectedType == null || unit.contentType == ui.selectedType
            val matchesQuery = trimmedQuery.isEmpty() ||
                unit.text.contains(trimmedQuery, ignoreCase = true) ||
                (unit.authorHandle?.contains(trimmedQuery, ignoreCase = true) == true) ||
                (item.llmPrediction?.rawOutput?.contains(trimmedQuery, ignoreCase = true) == true)
            val matchesResult = when (effectiveResultFilter) {
                ClassificationResultFilter.All -> true
                ClassificationResultFilter.InvalidOutput -> item.isInvalidLlmPrediction
                ClassificationResultFilter.PredictedPositive -> if (isLlmRun) {
                    item.isScored && !item.isInvalidLlmPrediction &&
                        item.predictedLabels.isNotEmpty() &&
                        (negativeClassLabel == null || !item.predictedLabels.first().equals(negativeClassLabel, ignoreCase = true))
                } else {
                    item.isScored && item.isPositive
                }
                ClassificationResultFilter.PredictedNegative -> if (isLlmRun) {
                    item.isScored && !item.isInvalidLlmPrediction &&
                        negativeClassLabel != null &&
                        item.predictedLabels.firstOrNull()?.equals(negativeClassLabel, ignoreCase = true) == true
                } else {
                    item.isScored && !item.isPositive
                }
                is ClassificationResultFilter.PredictedLabel ->
                    item.isScored && item.predictedLabels.any { it.equals(effectiveResultFilter.label, ignoreCase = true) }
            }
            matchesType && matchesQuery && matchesResult
        }

        val resolvedPromptId = ui.selectedPromptId
            ?.takeIf { id -> llmConfig.prompts.any { it.id == id } }
            ?: llmConfig.prompts.firstOrNull()?.id

        SessionDetailUiState(
            session = session,
            allUnits = units,
            filteredUnits = filtered,
            selectedType = ui.selectedType,
            searchQuery = ui.searchQuery,
            feedPostCount = units.count { it.contentType == ContentType.FEED_POST },
            reelCount = units.count { it.contentType == ContentType.REEL },
            commentCount = units.count { it.contentType == ContentType.COMMENT },
            isModelConfigured = storage.isComplete,
            isLocalLlmConfigured = llmConfig.llmSnapshot.isConfigured,
            localLlmModelName = llmConfig.llmSnapshot.ggufModel?.name,
            selectedBackend = ui.selectedBackend,
            availablePrompts = llmConfig.prompts,
            selectedPromptId = resolvedPromptId,
            latestRun = latestRun,
            candidateLabelsText = ui.candidateLabelsText,
            confidenceThreshold = threshold,
            resultFilter = effectiveResultFilter,
            scoredUnitCount = scoredUnits.size,
            positiveUnitCount = positiveUnitCount,
            negativeUnitCount = negativeUnitCount,
            invalidUnitCount = invalidUnitCount,
            positiveCountsByLabel = positiveCountsByLabel,
            isExporting = ui.isExporting,
            exportMessage = ui.exportMessage,
            exportError = ui.exportError,
            classificationError = ui.classificationError,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = SessionDetailUiState(
            isModelConfigured = classifierManager.modelStore.snapshot.value.isComplete,
            isLocalLlmConfigured = localLlmManager?.modelStore?.snapshot?.value?.isConfigured == true,
            localLlmModelName = localLlmManager?.modelStore?.snapshot?.value?.ggufModel?.name,
        ),
    )

    fun selectBackend(backend: ClassifierBackendType) {
        controls.update { it.copy(selectedBackend = backend, classificationError = null) }
    }

    fun selectPrompt(promptId: Long?) {
        controls.update { it.copy(selectedPromptId = promptId, classificationError = null) }
    }

    fun selectType(contentType: ContentType?) {
        controls.update { it.copy(selectedType = contentType) }
    }

    fun updateSearchQuery(query: String) {
        controls.update { it.copy(searchQuery = query) }
    }

    fun updateCandidateLabelsText(text: String) {
        controls.update { it.copy(candidateLabelsText = text, classificationError = null) }
    }

    fun updateConfidenceThreshold(threshold: Float) {
        val clamped = threshold.coerceIn(0f, 1f)
        controls.update { it.copy(confidenceThreshold = clamped) }
    }

    fun selectResultFilter(filter: ClassificationResultFilter) {
        controls.update { it.copy(resultFilter = filter) }
    }

    fun runClassification() {
        when (controls.value.selectedBackend) {
            ClassifierBackendType.ONNX -> runOnnxClassification()
            ClassifierBackendType.LOCAL_LLM -> runLocalLlmClassification()
        }
    }

    private fun runOnnxClassification() {
        val current = controls.value
        val labels = SessionClassificationDefaults.parseCandidateLabels(current.candidateLabelsText)

        if (!classifierManager.modelStore.snapshot.value.isComplete) {
            controls.update {
                it.copy(
                    classificationError = "Import an ONNX model and tokenizer in the Model tab first.",
                )
            }
            return
        }
        if (labels.isEmpty()) {
            controls.update {
                it.copy(classificationError = "Enter at least one candidate label.")
            }
            return
        }

        val modelName = when (val status = classifierManager.status.value) {
            is ClassifierStatus.Loaded -> status.modelId
            is ClassifierStatus.ReadyToLoad -> status.onnxModelName
            else -> classifierManager.modelStore.snapshot.value.onnxModel?.name
                ?: ModelConfig.DEFAULT_MODEL_ID
        }

        viewModelScope.launch {
            controls.update { it.copy(classificationError = null) }
            runCatching {
                workScheduler.enqueueClassification(
                    sessionId = sessionId,
                    modelName = modelName,
                    candidateLabels = labels,
                    hypothesisTemplate = SessionClassificationDefaults.DEFAULT_HYPOTHESIS_TEMPLATE,
                )
            }.onFailure { err ->
                controls.update {
                    it.copy(
                        classificationError = err.message ?: "Failed to enqueue classification job.",
                    )
                }
            }
        }
    }

    private fun runLocalLlmClassification() {
        val ggufModel = localLlmManager?.modelStore?.snapshot?.value?.ggufModel
        if (ggufModel == null) {
            controls.update {
                it.copy(
                    classificationError = "Import a .gguf model in the Model → Local LLM tab first.",
                )
            }
            return
        }
        val state = uiState.value
        val prompt = state.availablePrompts.firstOrNull { it.id == state.selectedPromptId }
            ?: state.availablePrompts.firstOrNull()
        if (prompt == null) {
            controls.update {
                it.copy(
                    classificationError = "Create a Classification Prompt in the Model → Local LLM tab first.",
                )
            }
            return
        }

        val modelName = when (val llmStatus = localLlmManager.status.value) {
            is LocalLlmStatus.Loaded -> llmStatus.modelName
            is LocalLlmStatus.ReadyToLoad -> llmStatus.modelName
            else -> ggufModel.name
        }

        viewModelScope.launch {
            controls.update { it.copy(classificationError = null) }
            runCatching {
                workScheduler.enqueueLlmClassification(
                    sessionId = sessionId,
                    modelName = modelName,
                    prompt = prompt,
                )
            }.onFailure { err ->
                controls.update {
                    it.copy(
                        classificationError = err.message ?: "Failed to enqueue Local LLM classification job.",
                    )
                }
            }
        }
    }

    fun cancelClassification() {
        viewModelScope.launch {
            controls.update { it.copy(classificationError = null) }
            runCatching {
                workScheduler.cancelClassification(sessionId)
            }.onFailure { err ->
                controls.update {
                    it.copy(
                        classificationError = err.message ?: "Failed to cancel classification job.",
                    )
                }
            }
        }
    }

    fun exportSessionToUri(context: Context, uri: Uri) {
        val appContext = context.applicationContext
        val threshold = controls.value.confidenceThreshold
        viewModelScope.launch {
            controls.update {
                it.copy(isExporting = true, exportMessage = null, exportError = null)
            }
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val csv = csvExporter.exportSessionCsv(
                        sessionId = sessionId,
                        threshold = threshold,
                    )
                    SessionCsvSharer.writeToUri(appContext, uri, csv)
                }
            }
            controls.update { state ->
                result.fold(
                    onSuccess = {
                        state.copy(
                            isExporting = false,
                            exportMessage = "Exported Session #$sessionId to CSV.",
                        )
                    },
                    onFailure = { err ->
                        state.copy(
                            isExporting = false,
                            exportError = err.message ?: "Failed to export CSV.",
                        )
                    },
                )
            }
        }
    }

    fun shareSessionCsv(context: Context) {
        val threshold = controls.value.confidenceThreshold
        viewModelScope.launch {
            controls.update {
                it.copy(isExporting = true, exportMessage = null, exportError = null)
            }
            val result = runCatching {
                val fileName = SessionCsvExporter.defaultSessionFileName(sessionId)
                val csv = withContext(Dispatchers.IO) {
                    csvExporter.exportSessionCsv(
                        sessionId = sessionId,
                        threshold = threshold,
                    )
                }
                SessionCsvSharer.shareCsv(context, fileName, csv)
            }
            controls.update { state ->
                result.fold(
                    onSuccess = {
                        state.copy(isExporting = false)
                    },
                    onFailure = { err ->
                        state.copy(
                            isExporting = false,
                            exportError = err.message ?: "Failed to share CSV.",
                        )
                    },
                )
            }
        }
    }

    fun dismissExportFeedback() {
        controls.update { it.copy(exportMessage = null, exportError = null) }
    }

    private data class SessionLlmConfigBundle(
        val llmSnapshot: LocalLlmStorageSnapshot,
        val prompts: List<ClassificationPrompt>,
    )

    private data class SessionDataBundle(
        val session: Session?,
        val units: List<ContentUnit>,
        val latestRun: SessionClassificationRun?,
        val scores: List<ContentUnitScore>,
        val llmPredictions: List<ContentUnitLlmPrediction>,
    )

    class Factory(
        private val sessionId: Long,
        private val sessionRepository: SessionRepository,
        private val contentUnitRepository: ContentUnitRepository,
        private val classificationRepository: SessionClassificationRepository,
        private val workScheduler: SessionClassificationWorkScheduler,
        private val classifierManager: ClassifierManager,
        private val csvExporter: SessionCsvExporter,
        private val localLlmManager: LocalLlmManager? = null,
        private val promptRepository: ClassificationPromptRepository? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SessionDetailViewModel(
                sessionId = sessionId,
                sessionRepository = sessionRepository,
                contentUnitRepository = contentUnitRepository,
                classificationRepository = classificationRepository,
                workScheduler = workScheduler,
                classifierManager = classifierManager,
                csvExporter = csvExporter,
                localLlmManager = localLlmManager,
                promptRepository = promptRepository,
            ) as T
        }
    }
}
