package com.screen.classifier.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.screen.classifier.data.SessionRepository
import com.screen.classifier.domain.Session
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SessionListUiState(
    val isAccessibilityEnabled: Boolean = false,
    val sessions: List<Session> = emptyList(),
)

class SessionListViewModel(
    private val sessionRepository: SessionRepository,
    private val checkAccessibilityEnabled: () -> Boolean,
) : ViewModel() {

    private val accessibilityEnabled = MutableStateFlow(checkAccessibilityEnabled())

    val uiState: StateFlow<SessionListUiState> = combine(
        accessibilityEnabled,
        sessionRepository.observeSessions(),
    ) { enabled, sessions ->
        SessionListUiState(
            isAccessibilityEnabled = enabled,
            sessions = sessions,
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

    class Factory(
        private val sessionRepository: SessionRepository,
        private val checkAccessibilityEnabled: () -> Boolean,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SessionListViewModel(
                sessionRepository = sessionRepository,
                checkAccessibilityEnabled = checkAccessibilityEnabled,
            ) as T
        }
    }
}
