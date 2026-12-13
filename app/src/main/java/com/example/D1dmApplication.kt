package com.example

import android.app.Application
import com.example.core.di.AppContainer
import com.example.engine.download.DownloadWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class D1dmApplication : Application() {

    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        DownloadWorker.ensureNotificationChannel(this)
        appScope.launch {
            container.downloadRepository.recoverOnStartup()
        }
    }
}
