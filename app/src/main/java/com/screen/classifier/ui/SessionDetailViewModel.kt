package com.screen.classifier.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.screen.classifier.classifier.ClassifierManager
import com.screen.classifier.classifier.ClassifierStatus
import com.screen.classifier.classifier.ModelConfig
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.SessionClassificationRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.ContentUnit
import com.screen.classifier.domain.ContentUnitScore
import com.screen.classifier.domain.Session
import com.screen.classifier.domain.SessionClassificationDefaults
import com.screen.classifier.domain.SessionClassificationRun
import com.screen.classifier.domain.ThresholdEvaluator
import com.screen.classifier.export.SessionCsvExporter
import com.screen.classifier.export.SessionCsvSharer
import com.screen.classifier.session.SessionClassificationWorkScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface ClassificationResultFilter {
    data object All : ClassificationResultFilter
    data object PredictedPositive : ClassificationResultFilter
    data object PredictedNegative : ClassificationResultFilter
    data class PredictedLabel(val label: String) : ClassificationResultFilter
}

data class ClassifiedContentUnit(
    val unit: ContentUnit,
    val scores: List<ContentUnitScore>,
    val predictedLabels: List<String>,
) {
    val isScored: Boolean get() = scores.isNotEmpty()
    val isPositive: Boolean get() = predictedLabels.isNotEmpty()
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
    val latestRun: SessionClassificationRun? = null,
    val candidateLabelsText: String = SessionClassificationDefaults.DEFAULT_CANDIDATE_LABELS_TEXT,
    val hypothesisTemplate: String = SessionClassificationDefaults.DEFAULT_HYPOTHESIS_TEMPLATE,
    val confidenceThreshold: Float = SessionClassificationDefaults.DEFAULT_THRESHOLD,
    val resultFilter: ClassificationResultFilter = ClassificationResultFilter.All,
    val scoredUnitCount: Int = 0,
    val positiveUnitCount: Int = 0,
    val negativeUnitCount: Int = 0,
    val positiveCountsByLabel: Map<String, Int> = emptyMap(),
    val isExporting: Boolean = false,
    val exportMessage: String? = null,
    val exportError: String? = null,
    val classificationError: String? = null,
)

private data class SessionDetailControlsState(
    val selectedType: ContentType? = null,
    val searchQuery: String = "",
    val candidateLabelsText: String = SessionClassificationDefaults.DEFAULT_CANDIDATE_LABELS_TEXT,
    val hypothesisTemplate: String = SessionClassificationDefaults.DEFAULT_HYPOTHESIS_TEMPLATE,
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
) : ViewModel() {

    private val controls = MutableStateFlow(SessionDetailControlsState())

    val uiState: StateFlow<SessionDetailUiState> = combine(
        combine(
            sessionRepository.observeSession(sessionId),
            contentUnitRepository.observeContentUnitsForSession(sessionId),
            classificationRepository.observeLatestRun(sessionId),
            classificationRepository.observeLatestScores(sessionId),
        ) { session, units, latestRun, scores ->
            Quadruple(session, units, latestRun, scores)
        },
        classifierManager.modelStore.snapshot,
        controls,
    ) { (session, units, latestRun, scores), storage, ui ->
        val scoresByUnitId = scores.groupBy { it.contentUnitId }
        val threshold = ui.confidenceThreshold
        val classifiedUnits = units.map { unit ->
            val unitScores = scoresByUnitId[unit.id].orEmpty().sortedByDescending { it.probability }
            val predicted = ThresholdEvaluator.predictedLabels(unitScores, threshold)
            ClassifiedContentUnit(
                unit = unit,
                scores = unitScores,
                predictedLabels = predicted,
            )
        }

        val scoredUnits = classifiedUnits.filter { it.isScored }
        val positiveUnitCount = scoredUnits.count { it.isPositive }
        val negativeUnitCount = scoredUnits.count { !it.isPositive }
        val runLabels = latestRun?.labels.orEmpty()
        val positiveCountsByLabel = runLabels.associateWith { label ->
            scoredUnits.count { label in it.predictedLabels }
        }

        val effectiveResultFilter = if (
            ui.resultFilter is ClassificationResultFilter.PredictedLabel &&
            ui.resultFilter.label !in runLabels
        ) {
            ClassificationResultFilter.All
        } else {
            ui.resultFilter
        }

        val trimmedQuery = ui.searchQuery.trim()
        val filtered = classifiedUnits.filter { item ->
            val unit = item.unit
            val matchesType = ui.selectedType == null || unit.contentType == ui.selectedType
            val matchesQuery = trimmedQuery.isEmpty() ||
                unit.text.contains(trimmedQuery, ignoreCase = true) ||
                (unit.authorHandle?.contains(trimmedQuery, ignoreCase = true) == true)
            val matchesResult = when (effectiveResultFilter) {
                ClassificationResultFilter.All -> true
                ClassificationResultFilter.PredictedPositive -> item.isScored && item.isPositive
                ClassificationResultFilter.PredictedNegative -> item.isScored && !item.isPositive
                is ClassificationResultFilter.PredictedLabel ->
                    item.isScored && effectiveResultFilter.label in item.predictedLabels
            }
            matchesType && matchesQuery && matchesResult
        }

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
            latestRun = latestRun,
            candidateLabelsText = ui.candidateLabelsText,
            hypothesisTemplate = ui.hypothesisTemplate,
            confidenceThreshold = threshold,
            resultFilter = effectiveResultFilter,
            scoredUnitCount = scoredUnits.size,
            positiveUnitCount = positiveUnitCount,
            negativeUnitCount = negativeUnitCount,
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
        ),
    )

    fun selectType(contentType: ContentType?) {
        controls.update { it.copy(selectedType = contentType) }
    }

    fun updateSearchQuery(query: String) {
        controls.update { it.copy(searchQuery = query) }
    }

    fun updateCandidateLabelsText(text: String) {
        controls.update { it.copy(candidateLabelsText = text, classificationError = null) }
    }

    fun updateHypothesisTemplate(template: String) {
        controls.update { it.copy(hypothesisTemplate = template, classificationError = null) }
    }

    fun updateConfidenceThreshold(threshold: Float) {
        val clamped = threshold.coerceIn(0f, 1f)
        controls.update { it.copy(confidenceThreshold = clamped) }
    }

    fun selectResultFilter(filter: ClassificationResultFilter) {
        controls.update { it.copy(resultFilter = filter) }
    }

    fun runClassification() {
        val current = controls.value
        val labels = SessionClassificationDefaults.parseCandidateLabels(current.candidateLabelsText)
        val template = current.hypothesisTemplate.trim()
            .ifEmpty { SessionClassificationDefaults.DEFAULT_HYPOTHESIS_TEMPLATE }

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
                    hypothesisTemplate = template,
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

    private data class Quadruple<A, B, C, D>(
        val first: A,
        val second: B,
        val third: C,
        val fourth: D,
    )

    class Factory(
        private val sessionId: Long,
        private val sessionRepository: SessionRepository,
        private val contentUnitRepository: ContentUnitRepository,
        private val classificationRepository: SessionClassificationRepository,
        private val workScheduler: SessionClassificationWorkScheduler,
        private val classifierManager: ClassifierManager,
        private val csvExporter: SessionCsvExporter,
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
            ) as T
        }
    }
}
