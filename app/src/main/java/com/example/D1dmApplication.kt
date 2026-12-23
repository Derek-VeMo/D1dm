package com.example

import android.app.Application
import com.example.core.di.AppContainer
import com.example.engine.browser.FilterListUpdateWorker
import com.example.engine.download.DownloadWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class D1dmApplication : Application() {

    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        DownloadWorker.ensureNotificationChannel(this)
        FilterListUpdateWorker.schedulePeriodic(this)
        appScope.launch {
            runCatching {
                container.downloadRepository.recoverOnStartup()
                val customRules = runCatching {
                    container.settingsRepository.settings.first()
                        .customAdBlockRules
                        .takeIf { it.isNotBlank() }
                        ?.lines()
                }.getOrNull()
                val cacheReady = container.filterListManager.initializeFromCache(customRules)
                if (!cacheReady || container.filterListManager.hasMissingEnabledCaches()) {
                    FilterListUpdateWorker.enqueueInitialSyncIfNeeded(this@D1dmApplication)
                }
            }.getOrElse {
                // Gracefully handle initialization failure - continue with default settings
                // Log the error if needed
            }
        }
    }
}
