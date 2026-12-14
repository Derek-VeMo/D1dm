package com.example.core.di

import android.content.Context
import com.example.core.network.CookieBridge
import com.example.core.storage.ScopedStorageManager
import com.example.data.local.db.D1dmDatabase
import com.example.data.local.prefs.SettingsDataStore
import com.example.data.repository.BrowserRepository
import com.example.data.repository.DownloadRepository
import com.example.data.repository.SettingsRepository
import com.example.engine.browser.AdBlocker
import com.example.engine.browser.MediaSniffer
import com.example.engine.download.QueueCoordinator
import com.example.engine.download.SegmentedDownloader
import com.example.engine.media.HlsDashDownloader
import com.example.engine.update.AppUpdateManager
import okhttp3.OkHttpClient

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val okHttpClient: OkHttpClient = CookieBridge.createSharedOkHttpClient()
    val database: D1dmDatabase = D1dmDatabase.create(appContext)
    val settingsDataStore: SettingsDataStore = SettingsDataStore(appContext)
    val storageManager: ScopedStorageManager = ScopedStorageManager(appContext)

    val adBlocker: AdBlocker = AdBlocker()
    val mediaSniffer: MediaSniffer = MediaSniffer(adBlocker)

    val hlsDashDownloader: HlsDashDownloader = HlsDashDownloader(
        context = appContext,
        okHttpClient = okHttpClient,
        storageManager = storageManager
    )

    val segmentedDownloader: SegmentedDownloader = SegmentedDownloader(
        okHttpClient = okHttpClient,
        downloadDao = database.downloadDao(),
        storageManager = storageManager,
        streamDelegate = hlsDashDownloader
    )

    val queueCoordinator: QueueCoordinator = QueueCoordinator(
        context = appContext,
        downloadDao = database.downloadDao(),
        settingsDataStore = settingsDataStore,
        storageManager = storageManager
    )

    val downloadRepository: DownloadRepository = DownloadRepository(
        downloadDao = database.downloadDao(),
        queueCoordinator = queueCoordinator
    )

    val browserRepository: BrowserRepository = BrowserRepository(
        dao = database.browserDao()
    )

    val settingsRepository: SettingsRepository = SettingsRepository(
        dataStore = settingsDataStore
    )

    val appUpdateManager: AppUpdateManager = AppUpdateManager(
        context = appContext,
        okHttpClient = okHttpClient
    )
}
