package com.example.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.core.storage.StorageCleanupManager
import com.example.core.storage.StorageCleanupReport
import com.example.data.repository.SettingsRepository
import com.example.domain.model.AdBlockBackendKind
import com.example.domain.model.AppSettings
import com.example.domain.model.AppUpdateInfo
import com.example.domain.model.AppUpdateState
import com.example.domain.model.BlockingStrengthMode
import com.example.domain.model.OmnibarPosition
import com.example.domain.model.SearchEngineOption
import com.example.domain.model.ThemeMode
import com.example.engine.browser.AdBlocker
import com.example.engine.browser.EngineRuleStats
import com.example.engine.browser.FilterListId
import com.example.engine.browser.FilterListManager
import com.example.engine.browser.FilterListState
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
    private val adBlocker: AdBlocker? = null,
    private val filterListManager: FilterListManager? = null
) : ViewModel() {

    val settings: StateFlow<AppSettings> = settingsRepository.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = AppSettings()
    )

    val updateState: StateFlow<AppUpdateState>? = appUpdateManager?.state
    val cleanupReport: StateFlow<StorageCleanupReport?>? = storageCleanupManager?.lastReport

    val filterListsState: StateFlow<List<FilterListState>> =
        filterListManager?.listsState ?: MutableStateFlow(emptyList<FilterListState>()).asStateFlow()

    val isUpdatingFilterLists: StateFlow<Boolean> =
        filterListManager?.isUpdating ?: MutableStateFlow(false).asStateFlow()

    val engineRuleStats: StateFlow<EngineRuleStats> =
        adBlocker?.engineRuleStats ?: MutableStateFlow(EngineRuleStats()).asStateFlow()

    val activeAdBlockBackend: StateFlow<AdBlockBackendKind> =
        adBlocker?.activeBackend ?: MutableStateFlow(AdBlockBackendKind.KOTLIN_FALLBACK).asStateFlow()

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

    fun setBlockingStrength(mode: BlockingStrengthMode) {
        // Apply to the shared engine immediately, then persist.
        adBlocker?.abpEngine?.blockingStrength = mode
        viewModelScope.launch { settingsRepository.setBlockingStrength(mode) }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settingsRepository.setThemeMode(mode) }
    }

    fun setOmnibarPosition(position: OmnibarPosition) {
        viewModelScope.launch { settingsRepository.setOmnibarPosition(position) }
    }

    fun setIncognitoAllowMediaThirdPartyCookies(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setIncognitoAllowMediaThirdPartyCookies(enabled) }
    }

    fun setAutoDetectJsonMedia(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.setAutoDetectJsonMedia(enabled) }
    }

    fun setGithubToken(token: String) {
        viewModelScope.launch { settingsRepository.setGithubToken(token) }
    }

    fun saveAndReloadCustomRules(rawRules: String) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            settingsRepository.setCustomAdBlockRules(rawRules)
            adBlocker?.reloadRules(rawRules.lines())
        }
    }

    fun toggleFilterList(id: FilterListId, enabled: Boolean) {
        val manager = filterListManager ?: return
        viewModelScope.launch {
            manager.toggleList(id, enabled)
        }
    }

    fun updateFilterListsNow() {
        val manager = filterListManager ?: return
        viewModelScope.launch {
            manager.updateAllEnabledLists()
        }
    }

    companion object {
        fun factory(
            settingsRepository: SettingsRepository,
            appUpdateManager: AppUpdateManager? = null,
            storageCleanupManager: StorageCleanupManager? = null,
            adBlocker: AdBlocker? = null,
            filterListManager: FilterListManager? = null
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return SettingsViewModel(
                        settingsRepository = settingsRepository,
                        appUpdateManager = appUpdateManager,
                        storageCleanupManager = storageCleanupManager,
                        adBlocker = adBlocker,
                        filterListManager = filterListManager
                    ) as T
                }
            }
    }
}
