package com.screen.classifier

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.screen.classifier.accessibility.AccessibilityStatusChecker
import com.screen.classifier.inspector.InspectorDumpSharer
import com.screen.classifier.ui.EvaluationDatasetDetailScreen
import com.screen.classifier.ui.EvaluationDatasetDetailViewModel
import com.screen.classifier.ui.EvaluationDatasetsScreen
import com.screen.classifier.ui.EvaluationDatasetsViewModel
import com.screen.classifier.ui.InspectorScreen
import com.screen.classifier.ui.InspectorViewModel
import com.screen.classifier.ui.LocalLlmSetupViewModel
import com.screen.classifier.ui.ModelSetupViewModel
import com.screen.classifier.ui.ModelSubTab
import com.screen.classifier.ui.ModelTabScreen
import com.screen.classifier.ui.SessionDetailScreen
import com.screen.classifier.ui.SessionDetailViewModel
import com.screen.classifier.ui.SessionListScreen
import com.screen.classifier.ui.SessionListViewModel
import com.screen.classifier.ui.theme.ClassifierTheme

private enum class MainTab(val label: String, val title: String) {
    SESSIONS("Sessions", "Instagram Classifier"),
    EVALUATION("Evaluate", "Evaluation Datasets"),
    MODEL("Model", "Model Setup & Test"),
    INSPECTOR("Inspector", "Accessibility Inspector"),
}

class MainActivity : ComponentActivity() {

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as ClassifierApplication

        setContent {
            ClassifierTheme {
                var selectedTab by rememberSaveable { mutableStateOf(MainTab.SESSIONS) }
                var selectedModelSubTab by rememberSaveable { mutableStateOf(ModelSubTab.ONNX_ZERO_SHOT) }
                var selectedSessionId by rememberSaveable { mutableStateOf<Long?>(null) }
                var selectedDatasetId by rememberSaveable { mutableStateOf<Long?>(null) }

                val showingSessionDetail = selectedTab == MainTab.SESSIONS && selectedSessionId != null
                val showingDatasetDetail = selectedTab == MainTab.EVALUATION && selectedDatasetId != null
                BackHandler(enabled = showingSessionDetail) {
                    selectedSessionId = null
                }
                BackHandler(enabled = showingDatasetDetail) {
                    selectedDatasetId = null
                }

                val sessionListViewModel: SessionListViewModel = viewModel(
                    factory = SessionListViewModel.Factory(
                        sessionRepository = app.sessionRepository,
                        csvExporter = app.sessionCsvExporter,
                        checkAccessibilityEnabled = {
                            AccessibilityStatusChecker.isServiceEnabled(applicationContext)
                        },
                    ),
                )

                val inspectorViewModel: InspectorViewModel = viewModel(
                    factory = InspectorViewModel.Factory(
                        inspectorRecorder = app.inspectorRecorder,
                        dumpStore = app.inspectorDumpStore,
                        checkAccessibilityEnabled = {
                            AccessibilityStatusChecker.isServiceEnabled(applicationContext)
                        },
                    ),
                )

                val modelSetupViewModel: ModelSetupViewModel = viewModel(
                    factory = ModelSetupViewModel.Factory(
                        classifierManager = app.classifierManager,
                    ),
                )

                val localLlmSetupViewModel: LocalLlmSetupViewModel = viewModel(
                    factory = LocalLlmSetupViewModel.Factory(
                        localLlmManager = app.localLlmManager,
                        promptRepository = app.classificationPromptRepository,
                    ),
                )

                val evaluationDatasetsViewModel: EvaluationDatasetsViewModel = viewModel(
                    factory = EvaluationDatasetsViewModel.Factory(
                        repository = app.evaluationDatasetRepository,
                        sessionRepository = app.sessionRepository,
                        sessionClassificationRepository = app.sessionClassificationRepository,
                        workScheduler = app.evaluationWorkScheduler,
                        classifierManager = app.classifierManager,
                        localLlmManager = app.localLlmManager,
                        promptRepository = app.classificationPromptRepository,
                    ),
                )

                val navigateToModelSetup: (ModelSubTab) -> Unit = { subTab ->
                    selectedModelSubTab = subTab
                    selectedTab = MainTab.MODEL
                    when (subTab) {
                        ModelSubTab.ONNX_ZERO_SHOT -> modelSetupViewModel.refresh()
                        ModelSubTab.LOCAL_LLM -> localLlmSetupViewModel.refresh()
                    }
                }

                val lifecycleOwner = LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            sessionListViewModel.refreshAccessibilityStatus()
                            inspectorViewModel.refresh()
                            modelSetupViewModel.refresh()
                            localLlmSetupViewModel.refresh()
                            evaluationDatasetsViewModel.refreshModelStatus()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(observer)
                    }
                }

                val sessionListUiState by sessionListViewModel.uiState.collectAsStateWithLifecycle()
                val inspectorUiState by inspectorViewModel.uiState.collectAsStateWithLifecycle()
                val modelSetupUiState by modelSetupViewModel.uiState.collectAsStateWithLifecycle()
                val localLlmSetupUiState by localLlmSetupViewModel.uiState.collectAsStateWithLifecycle()
                val evaluationUiState by evaluationDatasetsViewModel.uiState.collectAsStateWithLifecycle()

                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    topBar = {
                        TopAppBar(
                            title = {
                                Text(
                                    when {
                                        showingSessionDetail -> "Session #$selectedSessionId"
                                        showingDatasetDetail -> "Evaluation Dataset"
                                        else -> selectedTab.title
                                    },
                                )
                            },
                            navigationIcon = {
                                when {
                                    showingSessionDetail -> {
                                        IconButton(onClick = { selectedSessionId = null }) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                                contentDescription = "Back to Sessions",
                                            )
                                        }
                                    }
                                    showingDatasetDetail -> {
                                        IconButton(onClick = { selectedDatasetId = null }) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                                contentDescription = "Back to Evaluation Datasets",
                                            )
                                        }
                                    }
                                }
                            },
                        )
                    },
                    bottomBar = {
                        NavigationBar {
                            NavigationBarItem(
                                selected = selectedTab == MainTab.SESSIONS,
                                onClick = {
                                    selectedTab = MainTab.SESSIONS
                                    selectedSessionId = null
                                },
                                icon = {
                                    Icon(
                                        imageVector = Icons.Default.History,
                                        contentDescription = MainTab.SESSIONS.label,
                                    )
                                },
                                label = { Text(MainTab.SESSIONS.label) },
                            )
                            NavigationBarItem(
                                selected = selectedTab == MainTab.EVALUATION,
                                onClick = {
                                    selectedTab = MainTab.EVALUATION
                                    selectedDatasetId = null
                                    evaluationDatasetsViewModel.refreshModelStatus()
                                },
                                icon = {
                                    Icon(
                                        imageVector = Icons.Default.Assessment,
                                        contentDescription = MainTab.EVALUATION.label,
                                    )
                                },
                                label = { Text(MainTab.EVALUATION.label) },
                            )
                            NavigationBarItem(
                                selected = selectedTab == MainTab.MODEL,
                                onClick = {
                                    selectedTab = MainTab.MODEL
                                    modelSetupViewModel.refresh()
                                    localLlmSetupViewModel.refresh()
                                },
                                icon = {
                                    Icon(
                                        imageVector = Icons.Default.Memory,
                                        contentDescription = MainTab.MODEL.label,
                                    )
                                },
                                label = { Text(MainTab.MODEL.label) },
                            )
                            NavigationBarItem(
                                selected = selectedTab == MainTab.INSPECTOR,
                                onClick = {
                                    selectedTab = MainTab.INSPECTOR
                                    inspectorViewModel.refresh()
                                },
                                icon = {
                                    Icon(
                                        imageVector = Icons.Default.BugReport,
                                        contentDescription = MainTab.INSPECTOR.label,
                                    )
                                },
                                label = { Text(MainTab.INSPECTOR.label) },
                            )
                        }
                    },
                ) { innerPadding ->
                    when (selectedTab) {
                        MainTab.SESSIONS -> {
                            val activeDetailId = selectedSessionId
                            if (activeDetailId != null) {
                                val detailViewModel: SessionDetailViewModel = viewModel(
                                    key = "session_detail_$activeDetailId",
                                    factory = SessionDetailViewModel.Factory(
                                        sessionId = activeDetailId,
                                        sessionRepository = app.sessionRepository,
                                        contentUnitRepository = app.contentUnitRepository,
                                        classificationRepository = app.sessionClassificationRepository,
                                        classificationRuns = app.sessionClassificationRuns,
                                        classifierManager = app.classifierManager,
                                        csvExporter = app.sessionCsvExporter,
                                        localLlmManager = app.localLlmManager,
                                        promptRepository = app.classificationPromptRepository,
                                    ),
                                )
                                val detailUiState by detailViewModel.uiState.collectAsStateWithLifecycle()
                                SessionDetailScreen(
                                    uiState = detailUiState,
                                    onSelectType = detailViewModel::selectType,
                                    onSearchQueryChanged = detailViewModel::updateSearchQuery,
                                    onSelectBackend = detailViewModel::selectBackend,
                                    onSelectPrompt = detailViewModel::selectPrompt,
                                    onCandidateLabelsChanged = detailViewModel::updateCandidateLabelsText,
                                    onRunClassification = detailViewModel::runClassification,
                                    onCancelClassification = detailViewModel::cancelClassification,
                                    onOpenModelSetup = navigateToModelSetup,
                                    onThresholdChanged = detailViewModel::updateConfidenceThreshold,
                                    onSelectResultFilter = detailViewModel::selectResultFilter,
                                    onExportSessionToUri = { uri ->
                                        detailViewModel.exportSessionToUri(this, uri)
                                    },
                                    onShareSessionCsv = {
                                        detailViewModel.shareSessionCsv(this)
                                    },
                                    onDismissExportFeedback = detailViewModel::dismissExportFeedback,
                                    modifier = Modifier.padding(innerPadding),
                                )
                            } else {
                                SessionListScreen(
                                    uiState = sessionListUiState,
                                    onOpenAccessibilitySettings = {
                                        AccessibilityStatusChecker.openAccessibilitySettings(this)
                                    },
                                    onSelectSession = { sessionId ->
                                        selectedSessionId = sessionId
                                    },
                                    onDeleteSession = sessionListViewModel::deleteSession,
                                    onExportAllToUri = { uri ->
                                        sessionListViewModel.exportAllSessionsToUri(this, uri)
                                    },
                                    onShareAllCsv = {
                                        sessionListViewModel.shareAllSessionsCsv(this)
                                    },
                                    onDismissExportFeedback = sessionListViewModel::dismissExportFeedback,
                                    modifier = Modifier.padding(innerPadding),
                                )
                            }
                        }
                        MainTab.EVALUATION -> {
                            val activeDatasetId = selectedDatasetId
                            if (activeDatasetId != null) {
                                val detailViewModel: EvaluationDatasetDetailViewModel = viewModel(
                                    key = "evaluation_detail_$activeDatasetId",
                                    factory = EvaluationDatasetDetailViewModel.Factory(
                                        datasetId = activeDatasetId,
                                        repository = app.evaluationDatasetRepository,
                                        sessionRepository = app.sessionRepository,
                                        groundTruthRepository = app.groundTruthRepository,
                                        workScheduler = app.evaluationWorkScheduler,
                                        classifierManager = app.classifierManager,
                                        csvExporter = app.evaluationCsvExporter,
                                        localLlmManager = app.localLlmManager,
                                        promptRepository = app.classificationPromptRepository,
                                    ),
                                )
                                val detailUiState by detailViewModel.uiState.collectAsStateWithLifecycle()
                                EvaluationDatasetDetailScreen(
                                    uiState = detailUiState,
                                    onSelectTab = detailViewModel::selectTab,
                                    onSelectLabelFilter = detailViewModel::selectLabelFilter,
                                    onLabelSearchQueryChanged = detailViewModel::updateLabelSearchQuery,
                                    onToggleShowPredictionsOnLabelTab = detailViewModel::setShowPredictionsOnLabelTab,
                                    onSetUnitGroundTruthLabels = detailViewModel::setUnitGroundTruthLabels,
                                    onToggleUnitGroundTruthLabel = detailViewModel::toggleUnitGroundTruthLabel,
                                    onClearUnitGroundTruth = detailViewModel::clearUnitGroundTruth,
                                    onOpenEditCandidateLabelsDialog = detailViewModel::openEditCandidateLabelsDialog,
                                    onDismissEditCandidateLabelsDialog = detailViewModel::dismissEditCandidateLabelsDialog,
                                    onUpdateEditCandidateLabelsText = detailViewModel::updateEditCandidateLabelsText,
                                    onConfirmEditCandidateLabels = detailViewModel::confirmEditCandidateLabels,
                                    onThresholdChanged = detailViewModel::updateConfidenceThreshold,
                                    onOpenEditSessionsDialog = detailViewModel::openEditSessionsDialog,
                                    onDismissEditSessionsDialog = detailViewModel::dismissEditSessionsDialog,
                                    onToggleEditSessionSelection = detailViewModel::toggleEditSessionSelection,
                                    onToggleEditSelectAllSessions = detailViewModel::toggleEditSelectAllSessions,
                                    onConfirmEditSessions = detailViewModel::confirmEditSessions,
                                    onSelectBackend = detailViewModel::selectBackend,
                                    onSelectPrompt = detailViewModel::selectPrompt,
                                    onSelectRun = detailViewModel::selectRun,
                                    onDeleteRun = detailViewModel::deleteRun,
                                    onOpenErrorDrillDown = detailViewModel::openErrorDrillDown,
                                    onOpenInvalidOutputsDrillDown = detailViewModel::openInvalidOutputsDrillDown,
                                    onCloseErrorDrillDown = detailViewModel::closeErrorDrillDown,
                                    onDrillDownOutcomeChanged = detailViewModel::updateDrillDownOutcome,
                                    onDrillDownShowInvalidChanged = detailViewModel::updateDrillDownShowInvalid,
                                    onDrillDownLabelChanged = detailViewModel::updateDrillDownLabel,
                                    onDrillDownSearchQueryChanged = detailViewModel::updateDrillDownSearchQuery,
                                    onRunClassification = detailViewModel::runClassification,
                                    onCancelClassification = detailViewModel::cancelClassification,
                                    onOpenModelSetup = navigateToModelSetup,
                                    onExportPredictionsToUri = { uri ->
                                        detailViewModel.exportPredictionsToUri(this, uri)
                                    },
                                    onSharePredictionsCsv = {
                                        detailViewModel.sharePredictionsCsv(this)
                                    },
                                    onExportSummaryMetricsToUri = { uri ->
                                        detailViewModel.exportSummaryMetricsToUri(this, uri)
                                    },
                                    onShareSummaryMetricsCsv = {
                                        detailViewModel.shareSummaryMetricsCsv(this)
                                    },
                                    onDismissFeedback = detailViewModel::dismissFeedback,
                                    modifier = Modifier.padding(innerPadding),
                                )
                            } else {
                                EvaluationDatasetsScreen(
                                    uiState = evaluationUiState,
                                    onPickCsvFile = { uri ->
                                        evaluationDatasetsViewModel.onCsvFileSelected(this, uri)
                                    },
                                    onUpdatePendingName = evaluationDatasetsViewModel::updatePendingDatasetName,
                                    onConfirmImport = evaluationDatasetsViewModel::confirmImport,
                                    onDismissPendingImport = evaluationDatasetsViewModel::dismissPendingImport,
                                    onOpenAddSessionsDialog = evaluationDatasetsViewModel::openAddSessionsDialog,
                                    onDismissAddSessionsDialog = evaluationDatasetsViewModel::dismissAddSessionsDialog,
                                    onToggleSessionSelection = evaluationDatasetsViewModel::toggleSessionSelection,
                                    onToggleSelectAllSessions = evaluationDatasetsViewModel::toggleSelectAllSessions,
                                    onUpdateAddSessionsName = evaluationDatasetsViewModel::updateAddSessionsDatasetName,
                                    onUpdateAddSessionsCandidateLabels = evaluationDatasetsViewModel::updateAddSessionsCandidateLabels,
                                    onConfirmCreateSessionDataset = evaluationDatasetsViewModel::confirmCreateSessionDataset,
                                    onSelectDataset = { datasetId ->
                                        selectedDatasetId = datasetId
                                    },
                                    onRunClassification = evaluationDatasetsViewModel::runClassification,
                                    onRunLlmClassification = evaluationDatasetsViewModel::runLlmClassification,
                                    onCancelClassification = evaluationDatasetsViewModel::cancelClassification,
                                    onDeleteDataset = evaluationDatasetsViewModel::deleteDataset,
                                    onOpenModelSetup = navigateToModelSetup,
                                    onDismissMessages = evaluationDatasetsViewModel::dismissMessages,
                                    modifier = Modifier.padding(innerPadding),
                                )
                            }
                        }
                        MainTab.MODEL -> {
                            ModelTabScreen(
                                selectedSubTab = selectedModelSubTab,
                                onSelectSubTab = { subTab ->
                                    selectedModelSubTab = subTab
                                    when (subTab) {
                                        ModelSubTab.ONNX_ZERO_SHOT -> modelSetupViewModel.refresh()
                                        ModelSubTab.LOCAL_LLM -> localLlmSetupViewModel.refresh()
                                    }
                                },
                                onnxUiState = modelSetupUiState,
                                onImportOnnxModel = { uri ->
                                    modelSetupViewModel.importOnnxModel(this, uri)
                                },
                                onImportTokenizer = { uri ->
                                    modelSetupViewModel.importTokenizer(this, uri)
                                },
                                onImportConfig = { uri ->
                                    modelSetupViewModel.importConfig(this, uri)
                                },
                                onLoadOnnxModel = modelSetupViewModel::loadModel,
                                onUnloadOnnxModel = modelSetupViewModel::unloadModel,
                                onRefreshOnnx = modelSetupViewModel::refresh,
                                onClearOnnxFiles = modelSetupViewModel::clearModelFiles,
                                onOnnxTestTextChanged = modelSetupViewModel::updateTestText,
                                onOnnxCandidateLabelsChanged = modelSetupViewModel::updateCandidateLabels,
                                onRunOnnxTest = modelSetupViewModel::runTestClassification,
                                localLlmUiState = localLlmSetupUiState,
                                onImportGgufModel = { uri ->
                                    localLlmSetupViewModel.importGgufModel(this, uri)
                                },
                                onLoadLocalLlm = localLlmSetupViewModel::loadModel,
                                onUnloadLocalLlm = localLlmSetupViewModel::unloadModel,
                                onRefreshLocalLlm = localLlmSetupViewModel::refresh,
                                onClearLocalLlmFiles = localLlmSetupViewModel::clearModelFiles,
                                onOpenCreatePrompt = localLlmSetupViewModel::openCreatePromptEditor,
                                onOpenEditPrompt = localLlmSetupViewModel::openEditPromptEditor,
                                onDismissPromptEditor = localLlmSetupViewModel::dismissPromptEditor,
                                onUpdateEditorName = localLlmSetupViewModel::updateEditorName,
                                onUpdateEditorInstructions = localLlmSetupViewModel::updateEditorInstructions,
                                onUpdateEditorClassLabel = localLlmSetupViewModel::updateEditorClassLabel,
                                onUpdateEditorClassCode = localLlmSetupViewModel::updateEditorClassCode,
                                onAddEditorClassRow = localLlmSetupViewModel::addEditorClassRow,
                                onRemoveEditorClassRow = localLlmSetupViewModel::removeEditorClassRow,
                                onSelectEditorNegativeClass = localLlmSetupViewModel::selectEditorNegativeClass,
                                onSavePromptEditor = localLlmSetupViewModel::savePromptEditor,
                                onDeletePrompt = localLlmSetupViewModel::deletePrompt,
                                onSelectTestPrompt = localLlmSetupViewModel::selectTestPrompt,
                                onLocalLlmTestTextChanged = localLlmSetupViewModel::updateTestText,
                                onRunLocalLlmTest = localLlmSetupViewModel::runAdHocTest,
                                modifier = Modifier.padding(innerPadding),
                            )
                        }
                        MainTab.INSPECTOR -> {
                            InspectorScreen(
                                uiState = inspectorUiState,
                                onToggleInspector = inspectorViewModel::setInspectorEnabled,
                                onOpenAccessibilitySettings = {
                                    AccessibilityStatusChecker.openAccessibilitySettings(this)
                                },
                                onRefresh = inspectorViewModel::refresh,
                                onShareDump = { dump ->
                                    InspectorDumpSharer.shareDump(this, dump.file)
                                },
                                onDeleteDump = inspectorViewModel::deleteDump,
                                onClearAllDumps = inspectorViewModel::clearAllDumps,
                                onPreviewDump = inspectorViewModel::openPreview,
                                onDismissPreview = inspectorViewModel::dismissPreview,
                                modifier = Modifier.padding(innerPadding),
                            )
                        }
                    }
                }
            }
        }
    }
}
