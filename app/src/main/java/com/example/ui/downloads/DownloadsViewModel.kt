package com.example.ui.downloads

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.core.storage.ScopedStorageManager
import com.example.data.repository.DownloadRepository
import com.example.data.repository.SettingsRepository
import com.example.domain.model.AppSettings
import com.example.domain.model.DownloadStatus
import com.example.domain.model.DownloadTask
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class DownloadFilter(val label: String) {
    ALL("Todas"),
    ACTIVE("Activas"),
    SCHEDULED("Programadas"),
    COMPLETED("Completadas")
}

data class DownloadsUiState(
    val downloads: List<DownloadTask> = emptyList(),
    val selectedFilter: DownloadFilter = DownloadFilter.ALL,
    val settings: AppSettings = AppSettings(),
    val showNewDownloadDialog: Boolean = false
) {
    val filteredDownloads: List<DownloadTask>
        get() = when (selectedFilter) {
            DownloadFilter.ALL -> downloads
            DownloadFilter.ACTIVE -> downloads.filter {
                it.status.isActive || it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.PAUSED
            }
            DownloadFilter.SCHEDULED -> downloads.filter { it.status == DownloadStatus.SCHEDULED }
            DownloadFilter.COMPLETED -> downloads.filter { it.status == DownloadStatus.COMPLETED }
        }
}

class DownloadsViewModel(
    private val downloadRepository: DownloadRepository,
    private val settingsRepository: SettingsRepository,
    val storageManager: ScopedStorageManager
) : ViewModel() {

    private val _filter = MutableStateFlow(DownloadFilter.ALL)
    private val _showNewDialog = MutableStateFlow(false)

    val uiState: StateFlow<DownloadsUiState> = combine(
        downloadRepository.allDownloads,
        _filter,
        settingsRepository.settings,
        _showNewDialog
    ) { list, filter, settings, showDialog ->
        DownloadsUiState(
            downloads = list,
            selectedFilter = filter,
            settings = settings,
            showNewDownloadDialog = showDialog
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = DownloadsUiState()
    )

    fun setFilter(filter: DownloadFilter) {
        _filter.value = filter
    }

    fun openNewDownloadDialog() {
        _showNewDialog.value = true
    }

    fun closeNewDownloadDialog() {
        _showNewDialog.value = false
    }

    fun startNewDownload(
        url: String,
        fileName: String?,
        connections: Int,
        wifiOnly: Boolean,
        scheduledAtMillis: Long?,
        speedLimitKBps: Int
    ) {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank()) return
        viewModelScope.launch {
            downloadRepository.enqueueDownload(
                url = cleanUrl,
                suggestedFileName = fileName?.takeIf { it.isNotBlank() },
                connectionsCount = connections,
                wifiOnly = wifiOnly,
                scheduledAtMillis = scheduledAtMillis,
                speedLimitKBps = speedLimitKBps
            )
            _showNewDialog.value = false
        }
    }

    fun pauseDownload(id: Long) {
        viewModelScope.launch { downloadRepository.pause(id) }
    }

    fun resumeDownload(id: Long) {
        viewModelScope.launch { downloadRepository.resume(id) }
    }

    fun deleteDownload(id: Long) {
        viewModelScope.launch { downloadRepository.delete(id) }
    }

    fun clearFinished() {
        viewModelScope.launch { downloadRepository.clearFinished() }
    }

    companion object {
        fun factory(
            downloadRepository: DownloadRepository,
            settingsRepository: SettingsRepository,
            storageManager: ScopedStorageManager
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return DownloadsViewModel(
                    downloadRepository = downloadRepository,
                    settingsRepository = settingsRepository,
                    storageManager = storageManager
                ) as T
            }
        }
    }
}
