package com.example.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.repository.SettingsRepository
import com.example.domain.model.AppSettings
import com.example.domain.model.AppUpdateInfo
import com.example.domain.model.AppUpdateState
import com.example.domain.model.SearchEngineOption
import com.example.domain.model.ThemeMode
import com.example.engine.update.AppUpdateManager
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    private val appUpdateManager: AppUpdateManager? = null
) : ViewModel() {

    val settings: StateFlow<AppSettings> = settingsRepository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = AppSettings()
    )

    val updateState: StateFlow<AppUpdateState>? = appUpdateManager?.state

    fun checkForUpdatesManual() {
        appUpdateManager?.checkForUpdates(manual = true)
    }

    fun startAppUpdate(info: AppUpdateInfo) {
        appUpdateManager?.startDownloadAndInstall(info)
    }

    fun showUpdateDialog() {
        appUpdateManager?.showUpdateDialog()
    }

    fun setSearchEngine(option: SearchEngineOption) {
        viewModelScope.launch { settingsRepository.setSearchEngine(option) }
    }

    fun setMaxConnections(count: Int) {
        viewModelScope.launch { settingsRepository.setMaxConnections(count) }
    }

    fun setMaxConcurrentDownloads(count: Int) {
        viewModelScope.launch { settingsRepository.setMaxConcurrentDownloads(count) }
    }

    fun setSpeedLimitKBps(kbps: Int) {
        viewModelScope.launch { settingsRepository.setSpeedLimitKBps(kbps) }
    }

    fun setWifiOnlyDefault(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setWifiOnlyDefault(enabled) }
    }

    fun setAdBlockEnabled(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAdBlockEnabled(enabled) }
    }

    fun setBlockPopups(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setBlockPopups(enabled) }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    }

    companion object {
        fun factory(
            settingsRepository: SettingsRepository,
            appUpdateManager: AppUpdateManager? = null
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return SettingsViewModel(settingsRepository, appUpdateManager) as T
                }
            }
    }
}
