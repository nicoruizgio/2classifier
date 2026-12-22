package com.screen.classifier.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.ContentUnit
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

data class SessionDetailUiState(
    val session: Session? = null,
    val allUnits: List<ContentUnit> = emptyList(),
    val filteredUnits: List<ContentUnit> = emptyList(),
    val selectedType: ContentType? = null,
    val searchQuery: String = "",
    val feedPostCount: Int = 0,
    val reelCount: Int = 0,
    val commentCount: Int = 0,
    val isExporting: Boolean = false,
    val exportMessage: String? = null,
    val exportError: String? = null,
)

private data class SessionDetailExportState(
    val isExporting: Boolean = false,
    val exportMessage: String? = null,
    val exportError: String? = null,
)

class SessionDetailViewModel(
    private val sessionId: Long,
    sessionRepository: SessionRepository,
    contentUnitRepository: ContentUnitRepository,
    private val csvExporter: SessionCsvExporter,
) : ViewModel() {

    private val selectedType = MutableStateFlow<ContentType?>(null)
    private val searchQuery = MutableStateFlow("")
    private val exportState = MutableStateFlow(SessionDetailExportState())

    val uiState: StateFlow<SessionDetailUiState> = combine(
        sessionRepository.observeSession(sessionId),
        contentUnitRepository.observeContentUnitsForSession(sessionId),
        selectedType,
        searchQuery,
        exportState,
    ) { session, units, typeFilter, query, export ->
        val trimmedQuery = query.trim()
        val filtered = units.filter { unit ->
            val matchesType = typeFilter == null || unit.contentType == typeFilter
            val matchesQuery = trimmedQuery.isEmpty() ||
                unit.text.contains(trimmedQuery, ignoreCase = true) ||
                (unit.authorHandle?.contains(trimmedQuery, ignoreCase = true) == true)
            matchesType && matchesQuery
        }

        SessionDetailUiState(
            session = session,
            allUnits = units,
            filteredUnits = filtered,
            selectedType = typeFilter,
            searchQuery = query,
            feedPostCount = units.count { it.contentType == ContentType.FEED_POST },
            reelCount = units.count { it.contentType == ContentType.REEL },
            commentCount = units.count { it.contentType == ContentType.COMMENT },
            isExporting = export.isExporting,
            exportMessage = export.exportMessage,
            exportError = export.exportError,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = SessionDetailUiState(),
    )

    fun selectType(contentType: ContentType?) {
        selectedType.value = contentType
    }

    fun updateSearchQuery(query: String) {
        searchQuery.value = query
    }

    fun exportSessionToUri(context: Context, uri: Uri) {
        val appContext = context.applicationContext
        viewModelScope.launch {
            exportState.update {
                it.copy(isExporting = true, exportMessage = null, exportError = null)
            }
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val csv = csvExporter.exportSessionCsv(sessionId)
                    SessionCsvSharer.writeToUri(appContext, uri, csv)
                }
            }
            exportState.update {
                result.fold(
                    onSuccess = {
                        SessionDetailExportState(
                            isExporting = false,
                            exportMessage = "Exported Session #$sessionId to CSV.",
                        )
                    },
                    onFailure = { err ->
                        SessionDetailExportState(
                            isExporting = false,
                            exportError = err.message ?: "Failed to export CSV.",
                        )
                    },
                )
            }
        }
    }

    fun shareSessionCsv(context: Context) {
        viewModelScope.launch {
            exportState.update {
                it.copy(isExporting = true, exportMessage = null, exportError = null)
            }
            val result = runCatching {
                val fileName = SessionCsvExporter.defaultSessionFileName(sessionId)
                val csv = withContext(Dispatchers.IO) {
                    csvExporter.exportSessionCsv(sessionId)
                }
                SessionCsvSharer.shareCsv(context, fileName, csv)
            }
            exportState.update {
                result.fold(
                    onSuccess = {
                        SessionDetailExportState(isExporting = false)
                    },
                    onFailure = { err ->
                        SessionDetailExportState(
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
        private val sessionId: Long,
        private val sessionRepository: SessionRepository,
        private val contentUnitRepository: ContentUnitRepository,
        private val csvExporter: SessionCsvExporter,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SessionDetailViewModel(
                sessionId = sessionId,
                sessionRepository = sessionRepository,
                contentUnitRepository = contentUnitRepository,
                csvExporter = csvExporter,
            ) as T
        }
    }
}
