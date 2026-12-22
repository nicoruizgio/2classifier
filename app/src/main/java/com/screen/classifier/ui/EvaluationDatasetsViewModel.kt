package com.screen.classifier.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.screen.classifier.classifier.ClassifierManager
import com.screen.classifier.classifier.ClassifierStatus
import com.screen.classifier.classifier.LocalLlmManager
import com.screen.classifier.classifier.LocalLlmStatus
import com.screen.classifier.classifier.LocalLlmStorageSnapshot
import com.screen.classifier.classifier.ZeroShotClassifier
import com.screen.classifier.data.ClassificationPromptRepository
import com.screen.classifier.data.EvaluationDatasetRepository
import com.screen.classifier.data.SessionClassificationRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.domain.ClassificationPrompt
import com.screen.classifier.domain.EvaluationDataset
import com.screen.classifier.domain.Session
import com.screen.classifier.domain.SessionClassificationDefaults
import com.screen.classifier.evaluation.EvaluationCsvParseResult
import com.screen.classifier.evaluation.EvaluationCsvParser
import com.screen.classifier.evaluation.EvaluationWorkScheduler
import com.screen.classifier.evaluation.ParsedEvaluationDataset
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

data class PendingCsvImport(
    val sourceFileName: String?,
    val datasetName: String,
    val parsed: ParsedEvaluationDataset,
)

data class AddSessionsDialogState(
    val selectedSessionIds: Set<Long> = emptySet(),
    val datasetName: String = "",
    val candidateLabelsText: String = SessionClassificationDefaults.DEFAULT_CANDIDATE_LABELS_TEXT,
    val hasManuallyEditedLabels: Boolean = false,
    val isSaving: Boolean = false,
    val errorMessage: String? = null,
)

data class EvaluationDatasetsUiState(
    val datasets: List<EvaluationDataset> = emptyList(),
    val availableSessions: List<Session> = emptyList(),
    val isModelConfigured: Boolean = false,
    val isLocalLlmConfigured: Boolean = false,
    val localLlmModelName: String? = null,
    val availablePrompts: List<ClassificationPrompt> = emptyList(),
    val classifierStatus: ClassifierStatus = ClassifierStatus.NotConfigured,
    val isParsingFile: Boolean = false,
    val isSavingImport: Boolean = false,
    val pendingImport: PendingCsvImport? = null,
    val addSessionsDialog: AddSessionsDialogState? = null,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
) {
    val isAnyBackendConfigured: Boolean
        get() = isModelConfigured || (isLocalLlmConfigured && availablePrompts.isNotEmpty())
}

private data class EvaluationInteractionState(
    val isParsingFile: Boolean = false,
    val isSavingImport: Boolean = false,
    val pendingImport: PendingCsvImport? = null,
    val addSessionsDialog: AddSessionsDialogState? = null,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
)

class EvaluationDatasetsViewModel(
    private val repository: EvaluationDatasetRepository,
    private val sessionRepository: SessionRepository,
    private val sessionClassificationRepository: SessionClassificationRepository,
    private val workScheduler: EvaluationWorkScheduler,
    private val classifierManager: ClassifierManager,
    private val localLlmManager: LocalLlmManager? = null,
    private val promptRepository: ClassificationPromptRepository? = null,
) : ViewModel() {

    private val interaction = MutableStateFlow(EvaluationInteractionState())

    private val llmConfigFlow: Flow<Pair<LocalLlmStorageSnapshot, List<ClassificationPrompt>>> = combine(
        localLlmManager?.modelStore?.snapshot ?: flowOf(LocalLlmStorageSnapshot(modelsDirectoryPath = "")),
        promptRepository?.observePrompts() ?: flowOf(emptyList()),
    ) { snapshot, prompts ->
        snapshot to prompts
    }

    val uiState: StateFlow<EvaluationDatasetsUiState> = combine(
        combine(
            repository.observeDatasets(),
            sessionRepository.observeSessions(),
            classifierManager.modelStore.snapshot,
            classifierManager.status,
        ) { datasets, sessions, storage, classifierStatus ->
            DatasetsCoreBundle(datasets, sessions, storage.isComplete, classifierStatus)
        },
        llmConfigFlow,
        interaction,
    ) { core, (llmSnapshot, prompts), ui ->
        EvaluationDatasetsUiState(
            datasets = core.datasets,
            availableSessions = core.sessions,
            isModelConfigured = core.isModelConfigured,
            isLocalLlmConfigured = llmSnapshot.isConfigured,
            localLlmModelName = llmSnapshot.ggufModel?.name,
            availablePrompts = prompts,
            classifierStatus = core.classifierStatus,
            isParsingFile = ui.isParsingFile,
            isSavingImport = ui.isSavingImport,
            pendingImport = ui.pendingImport,
            addSessionsDialog = ui.addSessionsDialog,
            errorMessage = ui.errorMessage,
            statusMessage = ui.statusMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = EvaluationDatasetsUiState(
            isModelConfigured = classifierManager.modelStore.snapshot.value.isComplete,
            isLocalLlmConfigured = localLlmManager?.modelStore?.snapshot?.value?.isConfigured == true,
            localLlmModelName = localLlmManager?.modelStore?.snapshot?.value?.ggufModel?.name,
            classifierStatus = classifierManager.status.value,
        ),
    )

    fun refreshModelStatus() {
        viewModelScope.launch {
            classifierManager.refreshStorage()
            localLlmManager?.refreshStorage()
        }
    }

    fun openAddSessionsDialog() {
        interaction.update {
            it.copy(
                addSessionsDialog = AddSessionsDialogState(),
                errorMessage = null,
                statusMessage = null,
            )
        }
    }

    fun dismissAddSessionsDialog() {
        interaction.update { it.copy(addSessionsDialog = null) }
    }

    fun toggleSessionSelection(sessionId: Long) {
        var updatedIds: Set<Long>? = null
        var shouldRefreshLabels = false
        interaction.update { current ->
            val dialog = current.addSessionsDialog ?: return@update current
            val nextIds = if (sessionId in dialog.selectedSessionIds) {
                dialog.selectedSessionIds - sessionId
            } else {
                dialog.selectedSessionIds + sessionId
            }
            updatedIds = nextIds
            shouldRefreshLabels = !dialog.hasManuallyEditedLabels
            current.copy(
                addSessionsDialog = dialog.copy(
                    selectedSessionIds = nextIds,
                    errorMessage = null,
                ),
            )
        }
        val ids = updatedIds
        if (shouldRefreshLabels && ids != null) {
            refreshPreFilledCandidateLabels(ids)
        }
    }

    fun toggleSelectAllSessions() {
        val currentSessionIds = uiState.value.availableSessions.map { it.id }.toSet()
        var updatedIds: Set<Long>? = null
        var shouldRefreshLabels = false
        interaction.update { current ->
            val dialog = current.addSessionsDialog ?: return@update current
            val allSelected = currentSessionIds.isNotEmpty() &&
                currentSessionIds.all { it in dialog.selectedSessionIds }
            val nextIds = if (allSelected) emptySet() else currentSessionIds
            updatedIds = nextIds
            shouldRefreshLabels = !dialog.hasManuallyEditedLabels
            current.copy(
                addSessionsDialog = dialog.copy(
                    selectedSessionIds = nextIds,
                    errorMessage = null,
                ),
            )
        }
        val ids = updatedIds
        if (shouldRefreshLabels && ids != null) {
            refreshPreFilledCandidateLabels(ids)
        }
    }

    fun updateAddSessionsDatasetName(name: String) {
        interaction.update { current ->
            val dialog = current.addSessionsDialog ?: return@update current
            current.copy(
                addSessionsDialog = dialog.copy(
                    datasetName = name,
                    errorMessage = null,
                ),
            )
        }
    }

    fun updateAddSessionsCandidateLabels(text: String) {
        interaction.update { current ->
            val dialog = current.addSessionsDialog ?: return@update current
            current.copy(
                addSessionsDialog = dialog.copy(
                    candidateLabelsText = text,
                    hasManuallyEditedLabels = true,
                    errorMessage = null,
                ),
            )
        }
    }

    fun confirmCreateSessionDataset() {
        val dialog = interaction.value.addSessionsDialog ?: return
        val cleanName = dialog.datasetName.trim()
        val labels = SessionClassificationDefaults.parseCandidateLabels(dialog.candidateLabelsText)

        if (dialog.selectedSessionIds.isEmpty()) {
            interaction.update {
                it.copy(
                    addSessionsDialog = dialog.copy(
                        errorMessage = "Select at least one Session.",
                    ),
                )
            }
            return
        }
        if (cleanName.isEmpty()) {
            interaction.update {
                it.copy(
                    addSessionsDialog = dialog.copy(
                        errorMessage = "Enter a name for the Evaluation Dataset.",
                    ),
                )
            }
            return
        }
        if (labels.isEmpty()) {
            interaction.update {
                it.copy(
                    addSessionsDialog = dialog.copy(
                        errorMessage = "Enter at least one candidate label.",
                    ),
                )
            }
            return
        }

        val selectedIds = dialog.selectedSessionIds.sorted()
        viewModelScope.launch {
            interaction.update { current ->
                current.copy(
                    addSessionsDialog = current.addSessionsDialog?.copy(
                        isSaving = true,
                        errorMessage = null,
                    ),
                )
            }
            val result = runCatching {
                repository.createSessionDataset(
                    name = cleanName,
                    sessionIds = selectedIds,
                    candidateLabels = labels,
                    hypothesisTemplate = ZeroShotClassifier.DEFAULT_HYPOTHESIS_TEMPLATE,
                )
            }
            interaction.update { current ->
                result.fold(
                    onSuccess = {
                        val sessionLabel = if (selectedIds.size == 1) "1 Session" else "${selectedIds.size} Sessions"
                        current.copy(
                            addSessionsDialog = null,
                            errorMessage = null,
                            statusMessage = "Created '$cleanName' from $sessionLabel.",
                        )
                    },
                    onFailure = { err ->
                        current.copy(
                            addSessionsDialog = current.addSessionsDialog?.copy(
                                isSaving = false,
                                errorMessage = err.message ?: "Failed to create Evaluation Dataset.",
                            ),
                        )
                    },
                )
            }
        }
    }

    private fun refreshPreFilledCandidateLabels(selectedIds: Set<Long>) {
        viewModelScope.launch {
            val inferred = if (selectedIds.isEmpty()) {
                emptyList()
            } else {
                sessionClassificationRepository.getLatestLabelsForSessions(selectedIds)
            }
            val nextText = if (inferred.isEmpty()) {
                SessionClassificationDefaults.DEFAULT_CANDIDATE_LABELS_TEXT
            } else {
                inferred.joinToString(", ")
            }
            interaction.update { current ->
                val dialog = current.addSessionsDialog ?: return@update current
                if (dialog.hasManuallyEditedLabels || dialog.selectedSessionIds != selectedIds) {
                    current
                } else {
                    current.copy(
                        addSessionsDialog = dialog.copy(candidateLabelsText = nextText),
                    )
                }
            }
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
                    hypothesisTemplate = ZeroShotClassifier.DEFAULT_HYPOTHESIS_TEMPLATE,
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

    fun runLlmClassification(datasetId: Long, promptId: Long) {
        val ggufModel = localLlmManager?.modelStore?.snapshot?.value?.ggufModel
        if (ggufModel == null) {
            interaction.update {
                it.copy(
                    errorMessage = "Import a .gguf model in the Model → Local LLM tab before running Local LLM classification.",
                )
            }
            return
        }
        val modelName = when (val status = localLlmManager.status.value) {
            is LocalLlmStatus.Loaded -> status.modelName
            is LocalLlmStatus.ReadyToLoad -> status.modelName
            else -> ggufModel.name
        }
        viewModelScope.launch {
            interaction.update { it.copy(errorMessage = null, statusMessage = null) }
            runCatching {
                workScheduler.enqueueLlmClassification(
                    datasetId = datasetId,
                    promptId = promptId,
                    modelName = modelName,
                )
            }.onFailure { err ->
                interaction.update {
                    it.copy(errorMessage = err.message ?: "Could not start Local LLM classification job.")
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

    private data class DatasetsCoreBundle(
        val datasets: List<EvaluationDataset>,
        val sessions: List<Session>,
        val isModelConfigured: Boolean,
        val classifierStatus: ClassifierStatus,
    )

    class Factory(
        private val repository: EvaluationDatasetRepository,
        private val sessionRepository: SessionRepository,
        private val sessionClassificationRepository: SessionClassificationRepository,
        private val workScheduler: EvaluationWorkScheduler,
        private val classifierManager: ClassifierManager,
        private val localLlmManager: LocalLlmManager? = null,
        private val promptRepository: ClassificationPromptRepository? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(EvaluationDatasetsViewModel::class.java)) {
                "Unknown ViewModel class: ${modelClass.name}"
            }
            return EvaluationDatasetsViewModel(
                repository = repository,
                sessionRepository = sessionRepository,
                sessionClassificationRepository = sessionClassificationRepository,
                workScheduler = workScheduler,
                classifierManager = classifierManager,
                localLlmManager = localLlmManager,
                promptRepository = promptRepository,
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
