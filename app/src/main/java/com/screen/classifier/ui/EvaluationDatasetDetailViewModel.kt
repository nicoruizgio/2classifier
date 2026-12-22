package com.screen.classifier.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.screen.classifier.classifier.ClassifierManager
import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.domain.ConfusionOutcome
import com.screen.classifier.domain.EvaluationDataset
import com.screen.classifier.domain.EvaluationMetricsCalculator
import com.screen.classifier.domain.EvaluationSummaryMetrics
import com.screen.classifier.domain.EvaluationUnitOutcome
import com.screen.classifier.evaluation.EvaluationWorkScheduler
import com.screen.classifier.export.EvaluationCsvExporter
import com.screen.classifier.export.SessionCsvSharer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ErrorDrillDownState(
    val outcome: ConfusionOutcome = ConfusionOutcome.FALSE_POSITIVE,
    val selectedLabel: String? = null,
    val searchQuery: String = "",
)

data class EvaluationDatasetDetailUiState(
    val dataset: EvaluationDataset? = null,
    val isModelConfigured: Boolean = false,
    val confidenceThreshold: Float = EvaluationMetricsCalculator.DEFAULT_THRESHOLD,
    val summary: EvaluationSummaryMetrics? = null,
    val unitOutcomes: List<EvaluationUnitOutcome> = emptyList(),
    val drillDown: ErrorDrillDownState? = null,
    val drillDownUnits: List<EvaluationUnitOutcome> = emptyList(),
    val drillDownFpCount: Int = 0,
    val drillDownFnCount: Int = 0,
    val isExporting: Boolean = false,
    val exportMessage: String? = null,
    val exportError: String? = null,
    val actionError: String? = null,
) {
    val hasScores: Boolean get() = (summary?.evaluatedUnitCount ?: 0) > 0
}

private data class EvaluationDetailControls(
    val confidenceThreshold: Float = EvaluationMetricsCalculator.DEFAULT_THRESHOLD,
    val drillDown: ErrorDrillDownState? = null,
    val isExporting: Boolean = false,
    val exportMessage: String? = null,
    val exportError: String? = null,
    val actionError: String? = null,
)

class EvaluationDatasetDetailViewModel(
    private val datasetId: Long,
    private val repository: EvaluationDatasetRepository,
    private val workScheduler: EvaluationWorkScheduler,
    private val classifierManager: ClassifierManager,
    private val csvExporter: EvaluationCsvExporter,
) : ViewModel() {

    private val controls = MutableStateFlow(EvaluationDetailControls())

    val uiState: StateFlow<EvaluationDatasetDetailUiState> = combine(
        combine(
            repository.observeDataset(datasetId),
            repository.observeUnits(datasetId),
            repository.observeScores(datasetId),
        ) { dataset, units, scores ->
            Triple(dataset, units, scores)
        },
        classifierManager.modelStore.snapshot,
        controls,
    ) { (dataset, units, scores), storage, ui ->
        val candidateLabels = dataset?.candidateLabels.orEmpty()
        val computed = if (dataset != null) {
            EvaluationMetricsCalculator.evaluate(
                candidateLabels = candidateLabels,
                units = units,
                scores = scores,
                threshold = ui.confidenceThreshold,
            )
        } else {
            null
        }

        val effectiveDrillDown = ui.drillDown?.let { dd ->
            val validLabel = if (
                dd.selectedLabel != null &&
                computed?.summary?.perLabel?.any { it.label.equals(dd.selectedLabel, ignoreCase = true) } == true
            ) {
                dd.selectedLabel
            } else {
                null
            }
            dd.copy(selectedLabel = validLabel)
        }

        val unitOutcomes = computed?.unitOutcomes.orEmpty()
        val drillDownUnits = if (effectiveDrillDown != null) {
            EvaluationMetricsCalculator.filterDrillDown(
                unitOutcomes = unitOutcomes,
                outcome = effectiveDrillDown.outcome,
                label = effectiveDrillDown.selectedLabel,
                searchQuery = effectiveDrillDown.searchQuery,
            )
        } else {
            emptyList()
        }

        val drillDownFpCount = if (effectiveDrillDown != null) {
            EvaluationMetricsCalculator.filterDrillDown(
                unitOutcomes = unitOutcomes,
                outcome = ConfusionOutcome.FALSE_POSITIVE,
                label = effectiveDrillDown.selectedLabel,
                searchQuery = effectiveDrillDown.searchQuery,
            ).size
        } else {
            0
        }

        val drillDownFnCount = if (effectiveDrillDown != null) {
            EvaluationMetricsCalculator.filterDrillDown(
                unitOutcomes = unitOutcomes,
                outcome = ConfusionOutcome.FALSE_NEGATIVE,
                label = effectiveDrillDown.selectedLabel,
                searchQuery = effectiveDrillDown.searchQuery,
            ).size
        } else {
            0
        }

        EvaluationDatasetDetailUiState(
            dataset = dataset,
            isModelConfigured = storage.isComplete,
            confidenceThreshold = ui.confidenceThreshold,
            summary = computed?.summary,
            unitOutcomes = unitOutcomes,
            drillDown = effectiveDrillDown,
            drillDownUnits = drillDownUnits,
            drillDownFpCount = drillDownFpCount,
            drillDownFnCount = drillDownFnCount,
            isExporting = ui.isExporting,
            exportMessage = ui.exportMessage,
            exportError = ui.exportError,
            actionError = ui.actionError,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = EvaluationDatasetDetailUiState(
            isModelConfigured = classifierManager.modelStore.snapshot.value.isComplete,
        ),
    )

    fun updateConfidenceThreshold(threshold: Float) {
        controls.update { it.copy(confidenceThreshold = threshold.coerceIn(0f, 1f)) }
    }

    fun openErrorDrillDown(outcome: ConfusionOutcome, label: String?) {
        controls.update {
            it.copy(
                drillDown = ErrorDrillDownState(
                    outcome = outcome,
                    selectedLabel = label,
                    searchQuery = "",
                ),
            )
        }
    }

    fun closeErrorDrillDown() {
        controls.update { it.copy(drillDown = null) }
    }

    fun updateDrillDownOutcome(outcome: ConfusionOutcome) {
        controls.update { state ->
            val current = state.drillDown ?: ErrorDrillDownState()
            state.copy(drillDown = current.copy(outcome = outcome))
        }
    }

    fun updateDrillDownLabel(label: String?) {
        controls.update { state ->
            val current = state.drillDown ?: ErrorDrillDownState()
            state.copy(drillDown = current.copy(selectedLabel = label))
        }
    }

    fun updateDrillDownSearchQuery(query: String) {
        controls.update { state ->
            val current = state.drillDown ?: ErrorDrillDownState()
            state.copy(drillDown = current.copy(searchQuery = query))
        }
    }

    fun runClassification() {
        if (!classifierManager.modelStore.snapshot.value.isComplete) {
            controls.update {
                it.copy(
                    actionError = "Import an ONNX model and SentencePiece tokenizer in the Model tab first.",
                )
            }
            return
        }
        viewModelScope.launch {
            controls.update { it.copy(actionError = null) }
            runCatching {
                workScheduler.enqueueClassification(datasetId)
            }.onFailure { err ->
                controls.update {
                    it.copy(actionError = err.message ?: "Could not start classification job.")
                }
            }
        }
    }

    fun cancelClassification() {
        viewModelScope.launch {
            controls.update { it.copy(actionError = null) }
            runCatching {
                workScheduler.cancelClassification(datasetId)
            }.onFailure { err ->
                controls.update {
                    it.copy(actionError = err.message ?: "Could not cancel classification job.")
                }
            }
        }
    }

    fun exportPredictionsToUri(context: Context, uri: Uri) {
        val appContext = context.applicationContext
        val threshold = controls.value.confidenceThreshold
        viewModelScope.launch {
            controls.update { it.copy(isExporting = true, exportMessage = null, exportError = null) }
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val csv = csvExporter.exportPredictionsCsv(datasetId, threshold)
                    SessionCsvSharer.writeToUri(appContext, uri, csv)
                }
            }
            controls.update { state ->
                result.fold(
                    onSuccess = {
                        state.copy(
                            isExporting = false,
                            exportMessage = "Exported per-unit predictions & scores to CSV.",
                        )
                    },
                    onFailure = { err ->
                        state.copy(
                            isExporting = false,
                            exportError = err.message ?: "Failed to export predictions CSV.",
                        )
                    },
                )
            }
        }
    }

    fun sharePredictionsCsv(context: Context) {
        val threshold = controls.value.confidenceThreshold
        viewModelScope.launch {
            controls.update { it.copy(isExporting = true, exportMessage = null, exportError = null) }
            val result = runCatching {
                val fileName = EvaluationCsvExporter.defaultPredictionsFileName(datasetId)
                val csv = withContext(Dispatchers.IO) {
                    csvExporter.exportPredictionsCsv(datasetId, threshold)
                }
                SessionCsvSharer.shareCsv(context, fileName, csv)
            }
            controls.update { state ->
                result.fold(
                    onSuccess = { state.copy(isExporting = false) },
                    onFailure = { err ->
                        state.copy(
                            isExporting = false,
                            exportError = err.message ?: "Failed to share predictions CSV.",
                        )
                    },
                )
            }
        }
    }

    fun exportSummaryMetricsToUri(context: Context, uri: Uri) {
        val appContext = context.applicationContext
        val threshold = controls.value.confidenceThreshold
        viewModelScope.launch {
            controls.update { it.copy(isExporting = true, exportMessage = null, exportError = null) }
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val csv = csvExporter.exportSummaryMetricsCsv(datasetId, threshold)
                    SessionCsvSharer.writeToUri(appContext, uri, csv)
                }
            }
            controls.update { state ->
                result.fold(
                    onSuccess = {
                        state.copy(
                            isExporting = false,
                            exportMessage = "Exported summary evaluation metrics to CSV.",
                        )
                    },
                    onFailure = { err ->
                        state.copy(
                            isExporting = false,
                            exportError = err.message ?: "Failed to export summary metrics CSV.",
                        )
                    },
                )
            }
        }
    }

    fun shareSummaryMetricsCsv(context: Context) {
        val threshold = controls.value.confidenceThreshold
        viewModelScope.launch {
            controls.update { it.copy(isExporting = true, exportMessage = null, exportError = null) }
            val result = runCatching {
                val fileName = EvaluationCsvExporter.defaultSummaryMetricsFileName(datasetId)
                val csv = withContext(Dispatchers.IO) {
                    csvExporter.exportSummaryMetricsCsv(datasetId, threshold)
                }
                SessionCsvSharer.shareCsv(context, fileName, csv)
            }
            controls.update { state ->
                result.fold(
                    onSuccess = { state.copy(isExporting = false) },
                    onFailure = { err ->
                        state.copy(
                            isExporting = false,
                            exportError = err.message ?: "Failed to share summary metrics CSV.",
                        )
                    },
                )
            }
        }
    }

    fun dismissFeedback() {
        controls.update { it.copy(exportMessage = null, exportError = null, actionError = null) }
    }

    class Factory(
        private val datasetId: Long,
        private val repository: EvaluationDatasetRepository,
        private val workScheduler: EvaluationWorkScheduler,
        private val classifierManager: ClassifierManager,
        private val csvExporter: EvaluationCsvExporter,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(EvaluationDatasetDetailViewModel::class.java)) {
                "Unknown ViewModel class: ${modelClass.name}"
            }
            return EvaluationDatasetDetailViewModel(
                datasetId = datasetId,
                repository = repository,
                workScheduler = workScheduler,
                classifierManager = classifierManager,
                csvExporter = csvExporter,
            ) as T
        }
    }
}
