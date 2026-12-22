package com.screen.classifier.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.screen.classifier.classifier.ClassifierManager
import com.screen.classifier.classifier.ClassifierStatus
import com.screen.classifier.classifier.ZeroShotClassifier
import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.domain.EvaluationDataset
import com.screen.classifier.evaluation.EvaluationCsvParseResult
import com.screen.classifier.evaluation.EvaluationCsvParser
import com.screen.classifier.evaluation.EvaluationWorkScheduler
import com.screen.classifier.evaluation.ParsedEvaluationDataset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PendingCsvImport(
    val sourceFileName: String?,
    val datasetName: String,
    val hypothesisTemplate: String,
    val parsed: ParsedEvaluationDataset,
)

data class EvaluationDatasetsUiState(
    val datasets: List<EvaluationDataset> = emptyList(),
    val isModelConfigured: Boolean = false,
    val classifierStatus: ClassifierStatus = ClassifierStatus.NotConfigured,
    val isParsingFile: Boolean = false,
    val isSavingImport: Boolean = false,
    val pendingImport: PendingCsvImport? = null,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
)

private data class EvaluationInteractionState(
    val isParsingFile: Boolean = false,
    val isSavingImport: Boolean = false,
    val pendingImport: PendingCsvImport? = null,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
)

class EvaluationDatasetsViewModel(
    private val repository: EvaluationDatasetRepository,
    private val workScheduler: EvaluationWorkScheduler,
    private val classifierManager: ClassifierManager,
) : ViewModel() {

    private val interaction = MutableStateFlow(EvaluationInteractionState())

    val uiState: StateFlow<EvaluationDatasetsUiState> = combine(
        repository.observeDatasets(),
        classifierManager.modelStore.snapshot,
        classifierManager.status,
        interaction,
    ) { datasets, storage, classifierStatus, ui ->
        EvaluationDatasetsUiState(
            datasets = datasets,
            isModelConfigured = storage.isComplete,
            classifierStatus = classifierStatus,
            isParsingFile = ui.isParsingFile,
            isSavingImport = ui.isSavingImport,
            pendingImport = ui.pendingImport,
            errorMessage = ui.errorMessage,
            statusMessage = ui.statusMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = EvaluationDatasetsUiState(
            isModelConfigured = classifierManager.modelStore.snapshot.value.isComplete,
            classifierStatus = classifierManager.status.value,
        ),
    )

    fun refreshModelStatus() {
        viewModelScope.launch {
            classifierManager.refreshStorage()
        }
    }

    fun onCsvFileSelected(context: Context, uri: Uri) {
        val appContext = context.applicationContext
        viewModelScope.launch {
            interaction.update {
                it.copy(
                    isParsingFile = true,
                    errorMessage = null,
                    statusMessage = null,
                )
            }

            val parseOutcome = withContext(Dispatchers.IO) {
                val fileName = resolveDisplayName(appContext, uri)
                val inputStream = appContext.contentResolver.openInputStream(uri)
                    ?: return@withContext fileName to EvaluationCsvParseResult.Failure(
                        "Could not open the selected CSV file.",
                    )
                val result = inputStream.use { stream ->
                    EvaluationCsvParser.parse(stream)
                }
                fileName to result
            }

            val (fileName, result) = parseOutcome
            interaction.update { current ->
                when (result) {
                    is EvaluationCsvParseResult.Success -> current.copy(
                        isParsingFile = false,
                        pendingImport = PendingCsvImport(
                            sourceFileName = fileName,
                            datasetName = defaultDatasetName(fileName),
                            hypothesisTemplate = ZeroShotClassifier.DEFAULT_HYPOTHESIS_TEMPLATE,
                            parsed = result.dataset,
                        ),
                        errorMessage = null,
                    )
                    is EvaluationCsvParseResult.Failure -> current.copy(
                        isParsingFile = false,
                        pendingImport = null,
                        errorMessage = result.formattedMessage(),
                    )
                }
            }
        }
    }

    fun updatePendingDatasetName(name: String) {
        interaction.update { current ->
            val pending = current.pendingImport ?: return@update current
            current.copy(
                pendingImport = pending.copy(datasetName = name),
                errorMessage = null,
            )
        }
    }

    fun updatePendingHypothesisTemplate(template: String) {
        interaction.update { current ->
            val pending = current.pendingImport ?: return@update current
            current.copy(
                pendingImport = pending.copy(hypothesisTemplate = template),
                errorMessage = null,
            )
        }
    }

    fun dismissPendingImport() {
        interaction.update { it.copy(pendingImport = null) }
    }

    fun confirmImport() {
        val pending = interaction.value.pendingImport ?: return
        val cleanName = pending.datasetName.trim()
        if (cleanName.isEmpty()) {
            interaction.update { it.copy(errorMessage = "Enter a name for the Evaluation Dataset.") }
            return
        }

        viewModelScope.launch {
            interaction.update {
                it.copy(
                    isSavingImport = true,
                    errorMessage = null,
                )
            }
            val result = runCatching {
                repository.importDataset(
                    name = cleanName,
                    sourceFileName = pending.sourceFileName,
                    parsed = pending.parsed,
                    hypothesisTemplate = pending.hypothesisTemplate,
                )
            }
            interaction.update { current ->
                result.fold(
                    onSuccess = {
                        current.copy(
                            isSavingImport = false,
                            pendingImport = null,
                            errorMessage = null,
                            statusMessage = "Imported '$cleanName' (${pending.parsed.units.size} units).",
                        )
                    },
                    onFailure = { err ->
                        current.copy(
                            isSavingImport = false,
                            errorMessage = err.message ?: "Failed to save Evaluation Dataset.",
                        )
                    },
                )
            }
        }
    }

    fun runClassification(datasetId: Long) {
        if (!classifierManager.modelStore.snapshot.value.isComplete) {
            interaction.update {
                it.copy(
                    errorMessage = "Import an ONNX model and SentencePiece tokenizer in the Model tab before running classification.",
                )
            }
            return
        }

        viewModelScope.launch {
            interaction.update { it.copy(errorMessage = null, statusMessage = null) }
            runCatching {
                workScheduler.enqueueClassification(datasetId)
            }.onFailure { err ->
                interaction.update {
                    it.copy(errorMessage = err.message ?: "Could not start classification job.")
                }
            }
        }
    }

    fun cancelClassification(datasetId: Long) {
        viewModelScope.launch {
            interaction.update { it.copy(errorMessage = null, statusMessage = null) }
            runCatching {
                workScheduler.cancelClassification(datasetId)
            }.onFailure { err ->
                interaction.update {
                    it.copy(errorMessage = err.message ?: "Could not cancel classification job.")
                }
            }
        }
    }

    fun deleteDataset(datasetId: Long) {
        viewModelScope.launch {
            interaction.update { it.copy(errorMessage = null, statusMessage = null) }
            runCatching {
                workScheduler.cancelClassification(datasetId)
                repository.deleteDataset(datasetId)
            }.onFailure { err ->
                interaction.update {
                    it.copy(errorMessage = err.message ?: "Could not delete Evaluation Dataset.")
                }
            }
        }
    }

    fun dismissMessages() {
        interaction.update { it.copy(errorMessage = null, statusMessage = null) }
    }

    class Factory(
        private val repository: EvaluationDatasetRepository,
        private val workScheduler: EvaluationWorkScheduler,
        private val classifierManager: ClassifierManager,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(EvaluationDatasetsViewModel::class.java)) {
                "Unknown ViewModel class: ${modelClass.name}"
            }
            return EvaluationDatasetsViewModel(
                repository = repository,
                workScheduler = workScheduler,
                classifierManager = classifierManager,
            ) as T
        }
    }

    companion object {
        private fun resolveDisplayName(context: Context, uri: Uri): String? {
            runCatching {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) {
                            val name = cursor.getString(idx)?.trim()
                            if (!name.isNullOrEmpty()) return name
                        }
                    }
                }
            }
            return uri.lastPathSegment?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() }
        }

        internal fun defaultDatasetName(sourceFileName: String?): String {
            val base = sourceFileName
                ?.substringAfterLast('/')
                ?.substringBeforeLast('.')
                ?.trim()
                .orEmpty()
            return base.ifEmpty { "Evaluation Dataset" }
        }
    }
}
