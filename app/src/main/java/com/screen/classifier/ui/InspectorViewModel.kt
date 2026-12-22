package com.screen.classifier.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.screen.classifier.inspector.AccessibilityInspectorRecorder
import com.screen.classifier.inspector.InspectorDumpFile
import com.screen.classifier.inspector.InspectorDumpStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class InspectorUiState(
    val isAccessibilityEnabled: Boolean = false,
    val isInspectorEnabled: Boolean = false,
    val dumps: List<InspectorDumpFile> = emptyList(),
    val dumpsDirectoryPath: String = "",
    val previewTitle: String? = null,
    val previewContent: String? = null,
)

class InspectorViewModel(
    private val inspectorRecorder: AccessibilityInspectorRecorder,
    private val dumpStore: InspectorDumpStore,
    private val checkAccessibilityEnabled: () -> Boolean,
) : ViewModel() {

    private val accessibilityEnabled = MutableStateFlow(checkAccessibilityEnabled())
    private val previewState = MutableStateFlow<Pair<String, String>?>(null)

    val uiState: StateFlow<InspectorUiState> = combine(
        accessibilityEnabled,
        inspectorRecorder.isEnabled,
        dumpStore.dumps,
        previewState,
    ) { accessibilityOn, inspectorOn, dumps, preview ->
        InspectorUiState(
            isAccessibilityEnabled = accessibilityOn,
            isInspectorEnabled = inspectorOn,
            dumps = dumps,
            dumpsDirectoryPath = dumpStore.dumpsDirectoryPath,
            previewTitle = preview?.first,
            previewContent = preview?.second,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = InspectorUiState(
            isAccessibilityEnabled = accessibilityEnabled.value,
            isInspectorEnabled = inspectorRecorder.isEnabled.value,
            dumps = dumpStore.dumps.value,
            dumpsDirectoryPath = dumpStore.dumpsDirectoryPath,
        ),
    )

    fun refresh() {
        accessibilityEnabled.value = checkAccessibilityEnabled()
        viewModelScope.launch(Dispatchers.IO) {
            dumpStore.refresh()
        }
    }

    fun setInspectorEnabled(enabled: Boolean) {
        inspectorRecorder.setEnabled(enabled)
    }

    fun deleteDump(fileName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            dumpStore.deleteDump(fileName)
            if (previewState.value?.first == fileName) {
                previewState.value = null
            }
        }
    }

    fun clearAllDumps() {
        viewModelScope.launch(Dispatchers.IO) {
            dumpStore.clearAllDumps()
            previewState.value = null
        }
    }

    fun openPreview(fileName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val content = dumpStore.readDumpPreview(fileName)
            if (content != null) {
                previewState.value = fileName to content
            }
        }
    }

    fun dismissPreview() {
        previewState.value = null
    }

    class Factory(
        private val inspectorRecorder: AccessibilityInspectorRecorder,
        private val dumpStore: InspectorDumpStore,
        private val checkAccessibilityEnabled: () -> Boolean,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return InspectorViewModel(
                inspectorRecorder = inspectorRecorder,
                dumpStore = dumpStore,
                checkAccessibilityEnabled = checkAccessibilityEnabled,
            ) as T
        }
    }
}
