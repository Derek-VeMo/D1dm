package com.example.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.core.storage.StorageCleanupManager
import com.example.core.storage.StorageCleanupReport
import com.example.data.repository.SettingsRepository
import com.example.domain.model.AppSettings
import com.example.domain.model.AppUpdateInfo
import com.example.domain.model.AppUpdateState
import com.example.domain.model.SearchEngineOption
import com.example.domain.model.ThemeMode
import com.example.engine.browser.AdBlocker
import com.example.engine.update.AppUpdateManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
    private val appUpdateManager: AppUpdateManager? = null,
    private val storageCleanupManager: StorageCleanupManager? = null,
    private val adBlocker: AdBlocker? = null
) : ViewModel() {

    val settings: StateFlow<AppSettings> = settingsRepository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = AppSettings()
    )

    val updateState: StateFlow<AppUpdateState>? = appUpdateManager?.state
    val cleanupReport: StateFlow<StorageCleanupReport?>? = storageCleanupManager?.lastReport

    private val _isCleaningStorage = MutableStateFlow(false)
    val isCleaningStorage: StateFlow<Boolean> = _isCleaningStorage.asStateFlow()

    fun cleanStorageNow() {
        val manager = storageCleanupManager ?: return
        if (_isCleaningStorage.value) return
        viewModelScope.launch {
            _isCleaningStorage.value = true
            runCatching {
                val keepUpdateApk = appUpdateManager?.state?.value is AppUpdateState.Downloading ||
                    appUpdateManager?.state?.value is AppUpdateState.ReadyToInstall
                manager.runManualCleanup(includeUpdateApks = !keepUpdateApk)
            }
            _isCleaningStorage.value = false
        }
    }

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

    fun setGithubToken(token: String) {
        viewModelScope.launch { settingsRepository.setGithubToken(token) }
    }

    fun saveAndReloadCustomRules(rawRules: String) {
        viewModelScope.launch {
            settingsRepository.setCustomAdBlockRules(rawRules)
            adBlocker?.reloadRules(rawRules.lines())
        }
    }

    companion object {
        fun factory(
            settingsRepository: SettingsRepository,
            appUpdateManager: AppUpdateManager? = null,
            storageCleanupManager: StorageCleanupManager? = null,
            adBlocker: AdBlocker? = null
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return SettingsViewModel(
                        settingsRepository = settingsRepository,
                        appUpdateManager = appUpdateManager,
                        storageCleanupManager = storageCleanupManager,
                        adBlocker = adBlocker
                    ) as T
                }
            }
    }
}
