package com.screen.classifier

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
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
import com.screen.classifier.ui.InspectorScreen
import com.screen.classifier.ui.InspectorViewModel
import com.screen.classifier.ui.SessionListScreen
import com.screen.classifier.ui.SessionListViewModel
import com.screen.classifier.ui.theme.ClassifierTheme

private enum class MainTab(val label: String, val title: String) {
    SESSIONS("Sessions", "Instagram Classifier"),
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

                val sessionListViewModel: SessionListViewModel = viewModel(
                    factory = SessionListViewModel.Factory(
                        sessionRepository = app.sessionRepository,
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

                val lifecycleOwner = LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            sessionListViewModel.refreshAccessibilityStatus()
                            inspectorViewModel.refresh()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(observer)
                    }
                }

                val sessionListUiState by sessionListViewModel.uiState.collectAsStateWithLifecycle()
                val inspectorUiState by inspectorViewModel.uiState.collectAsStateWithLifecycle()

                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    topBar = {
                        TopAppBar(
                            title = { Text(selectedTab.title) },
                        )
                    },
                    bottomBar = {
                        NavigationBar {
                            NavigationBarItem(
                                selected = selectedTab == MainTab.SESSIONS,
                                onClick = { selectedTab = MainTab.SESSIONS },
                                icon = {
                                    Icon(
                                        imageVector = Icons.Default.History,
                                        contentDescription = MainTab.SESSIONS.label,
                                    )
                                },
                                label = { Text(MainTab.SESSIONS.label) },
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
                            SessionListScreen(
                                uiState = sessionListUiState,
                                onOpenAccessibilitySettings = {
                                    AccessibilityStatusChecker.openAccessibilitySettings(this)
                                },
                                onDeleteSession = sessionListViewModel::deleteSession,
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
