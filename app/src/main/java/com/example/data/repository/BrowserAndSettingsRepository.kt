package com.example.data.repository

import com.example.data.local.db.BrowserDao
import com.example.data.local.db.BookmarkEntity
import com.example.data.local.db.HistoryEntity
import com.example.data.local.db.TabEntity
import com.example.data.local.prefs.SettingsDataStore
import com.example.domain.model.AppSettings
import com.example.domain.model.BlockingStrengthMode
import com.example.domain.model.BookmarkItem
import com.example.domain.model.BrowserTab
import com.example.domain.model.HistoryItem
import com.example.domain.model.OmnibarPosition
import com.example.domain.model.SearchEngineOption
import com.example.domain.model.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class SettingsRepository(private val dataStore: SettingsDataStore) {
    val settings: Flow<AppSettings> = dataStore.settings

    suspend fun setSearchEngine(option: SearchEngineOption) = dataStore.setSearchEngine(option)
    suspend fun setMaxConnections(count: Int) = dataStore.setMaxConnections(count)
    suspend fun setMaxConcurrentDownloads(count: Int) = dataStore.setMaxConcurrentDownloads(count)
    suspend fun setSpeedLimitKBps(kbps: Int) = dataStore.setSpeedLimitKBps(kbps)
    suspend fun setWifiOnlyDefault(enabled: Boolean) = dataStore.setWifiOnlyDefault(enabled)
    suspend fun setAdBlockEnabled(enabled: Boolean) = dataStore.setAdBlockEnabled(enabled)
    suspend fun setBlockPopups(enabled: Boolean) = dataStore.setBlockPopups(enabled)
    suspend fun setBlockingStrength(mode: BlockingStrengthMode) = dataStore.setBlockingStrength(mode)
    suspend fun setThemeMode(mode: ThemeMode) = dataStore.setThemeMode(mode)
    suspend fun setGithubToken(token: String) = dataStore.setGithubToken(token)
    suspend fun setCustomAdBlockRules(rules: String) = dataStore.setCustomAdBlockRules(rules)
    suspend fun setOmnibarPosition(position: OmnibarPosition) = dataStore.setOmnibarPosition(position)
    suspend fun setIncognitoAllowMediaThirdPartyCookies(enabled: Boolean) =
        dataStore.setIncognitoAllowMediaThirdPartyCookies(enabled)
    suspend fun setAutoDetectJsonMedia(enabled: Boolean) = dataStore.setAutoDetectJsonMedia(enabled)
}

class BrowserRepository(private val dao: BrowserDao) {
    val bookmarks: Flow<List<BookmarkItem>> =
        dao.observeBookmarks().map { list -> list.map { it.toDomain() } }

    val history: Flow<List<HistoryItem>> =
        dao.observeHistory().map { list -> list.map { it.toDomain() } }

    fun observeIsBookmarked(url: String): Flow<Boolean> = dao.observeIsBookmarked(url)

    suspend fun addBookmark(title: String, url: String) {
        dao.insertBookmark(
            BookmarkEntity(
                title = title.ifBlank { url },
                url = url,
                createdAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun removeBookmarkByUrl(url: String) = dao.deleteBookmarkByUrl(url)
    suspend fun removeBookmarkById(id: Long) = dao.deleteBookmarkById(id)

    suspend fun recordHistory(title: String, url: String) {
        if (url.isBlank() || url.startsWith("about:")) return
        dao.insertHistory(
            HistoryEntity(
                title = title.ifBlank { url },
                url = url,
                visitedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun deleteHistoryItem(id: Long) = dao.deleteHistoryItem(id)
    suspend fun clearHistory() = dao.clearHistory()

    suspend fun loadSavedTabs(): List<BrowserTab> =
        dao.getAllTabs().map { entity ->
            BrowserTab(
                id = entity.id,
                title = entity.title,
                url = entity.url,
                isIncognito = false
            )
        }

    suspend fun saveNormalTabs(tabs: List<BrowserTab>) {
        val now = System.currentTimeMillis()
        val entities = tabs.filter { !it.isIncognito }.mapIndexed { index, tab ->
            TabEntity(
                id = tab.id,
                title = tab.title,
                url = tab.url,
                position = index,
                updatedAt = now
            )
        }
        dao.replaceTabs(entities)
    }
}
