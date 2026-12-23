package com.screen.classifier.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.screen.classifier.coroutines.runCatchingCancellable
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.domain.Session
import com.screen.classifier.export.SessionCsvExporter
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

data class SessionListUiState(
    val isAccessibilityEnabled: Boolean = false,
    val sessions: List<Session> = emptyList(),
    val isExporting: Boolean = false,
    val exportMessage: String? = null,
    val exportError: String? = null,
)

private data class SessionListExportState(
    val isExporting: Boolean = false,
    val exportMessage: String? = null,
    val exportError: String? = null,
)

class SessionListViewModel(
    private val sessionRepository: SessionRepository,
    private val csvExporter: SessionCsvExporter,
    private val checkAccessibilityEnabled: () -> Boolean,
) : ViewModel() {

    private val accessibilityEnabled = MutableStateFlow(checkAccessibilityEnabled())
    private val exportState = MutableStateFlow(SessionListExportState())

    val uiState: StateFlow<SessionListUiState> = combine(
        accessibilityEnabled,
        sessionRepository.observeSessions(),
        exportState,
    ) { enabled, sessions, export ->
        SessionListUiState(
            isAccessibilityEnabled = enabled,
            sessions = sessions,
            isExporting = export.isExporting,
            exportMessage = export.exportMessage,
            exportError = export.exportError,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = SessionListUiState(
            isAccessibilityEnabled = accessibilityEnabled.value,
        ),
    )

    fun refreshAccessibilityStatus() {
        accessibilityEnabled.value = checkAccessibilityEnabled()
    }

    fun deleteSession(sessionId: Long) {
        viewModelScope.launch {
            sessionRepository.deleteSession(sessionId)
        }
    }

    fun exportAllSessionsToUri(context: Context, uri: Uri) {
        val appContext = context.applicationContext
        viewModelScope.launch {
            exportState.update {
                it.copy(isExporting = true, exportMessage = null, exportError = null)
            }
            val result = runCatchingCancellable {
                withContext(Dispatchers.IO) {
                    val csv = csvExporter.exportAllSessionsCsv()
                    SessionCsvSharer.writeToUri(appContext, uri, csv)
                }
            }
            exportState.update {
                result.fold(
                    onSuccess = {
                        SessionListExportState(
                            isExporting = false,
                            exportMessage = "Exported all Sessions to CSV.",
                        )
                    },
                    onFailure = { err ->
                        SessionListExportState(
                            isExporting = false,
                            exportError = err.message ?: "Failed to export CSV.",
                        )
                    },
                )
            }
        }
    }

    fun shareAllSessionsCsv(context: Context) {
        viewModelScope.launch {
            exportState.update {
                it.copy(isExporting = true, exportMessage = null, exportError = null)
            }
            val result = runCatchingCancellable {
                val fileName = SessionCsvExporter.defaultAllSessionsFileName()
                val csv = withContext(Dispatchers.IO) {
                    csvExporter.exportAllSessionsCsv()
                }
                SessionCsvSharer.shareCsv(context, fileName, csv)
            }
            exportState.update {
                result.fold(
                    onSuccess = {
                        SessionListExportState(isExporting = false)
                    },
                    onFailure = { err ->
                        SessionListExportState(
                            isExporting = false,
                            exportError = err.message ?: "Failed to share CSV.",
                        )
                    },
                )
            }
        }
    }

    fun dismissExportFeedback() {
        exportState.update { it.copy(exportMessage = null, exportError = null) }
    }

    class Factory(
        private val sessionRepository: SessionRepository,
        private val csvExporter: SessionCsvExporter,
        private val checkAccessibilityEnabled: () -> Boolean,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SessionListViewModel(
                sessionRepository = sessionRepository,
                csvExporter = csvExporter,
                checkAccessibilityEnabled = checkAccessibilityEnabled,
            ) as T
        }
    }
}
