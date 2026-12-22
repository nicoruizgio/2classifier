package com.screen.classifier.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.screen.classifier.data.ContentUnitRepository
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.domain.ContentType
import com.screen.classifier.domain.ContentUnit
import com.screen.classifier.domain.Session
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class SessionDetailUiState(
    val session: Session? = null,
    val allUnits: List<ContentUnit> = emptyList(),
    val filteredUnits: List<ContentUnit> = emptyList(),
    val selectedType: ContentType? = null,
    val searchQuery: String = "",
    val feedPostCount: Int = 0,
    val reelCount: Int = 0,
    val commentCount: Int = 0,
)

class SessionDetailViewModel(
    sessionId: Long,
    sessionRepository: SessionRepository,
    contentUnitRepository: ContentUnitRepository,
) : ViewModel() {

    private val selectedType = MutableStateFlow<ContentType?>(null)
    private val searchQuery = MutableStateFlow("")

    val uiState: StateFlow<SessionDetailUiState> = combine(
        sessionRepository.observeSession(sessionId),
        contentUnitRepository.observeContentUnitsForSession(sessionId),
        selectedType,
        searchQuery,
    ) { session, units, typeFilter, query ->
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

    class Factory(
        private val sessionId: Long,
        private val sessionRepository: SessionRepository,
        private val contentUnitRepository: ContentUnitRepository,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SessionDetailViewModel(
                sessionId = sessionId,
                sessionRepository = sessionRepository,
                contentUnitRepository = contentUnitRepository,
            ) as T
        }
    }
}
