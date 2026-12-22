package com.screen.classifier

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.screen.classifier.accessibility.AccessibilityStatusChecker
import com.screen.classifier.ui.SessionListScreen
import com.screen.classifier.ui.SessionListViewModel
import com.screen.classifier.ui.theme.ClassifierTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as ClassifierApplication

        setContent {
            ClassifierTheme {
                val viewModel: SessionListViewModel = viewModel(
                    factory = SessionListViewModel.Factory(
                        sessionRepository = app.sessionRepository,
                        checkAccessibilityEnabled = {
                            AccessibilityStatusChecker.isServiceEnabled(applicationContext)
                        },
                    ),
                )

                val lifecycleOwner = LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            viewModel.refreshAccessibilityStatus()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose {
                        lifecycleOwner.lifecycle.removeObserver(observer)
                    }
                }

                val uiState by viewModel.uiState.collectAsStateWithLifecycle()

                SessionListScreen(
                    uiState = uiState,
                    onOpenAccessibilitySettings = {
                        AccessibilityStatusChecker.openAccessibilitySettings(this)
                    },
                    onDeleteSession = viewModel::deleteSession,
                )
            }
        }
    }
}
