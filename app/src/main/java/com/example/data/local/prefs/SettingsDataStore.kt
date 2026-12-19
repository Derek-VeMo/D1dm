package com.example.data.local.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.domain.model.AppSettings
import com.example.domain.model.BlockingStrengthMode
import com.example.domain.model.OmnibarPosition
import com.example.domain.model.SearchEngineOption
import com.example.domain.model.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "d1dm_settings"
)

class SettingsDataStore(private val context: Context) {

    private object Keys {
        val SEARCH_ENGINE = stringPreferencesKey("search_engine")
        val MAX_CONNECTIONS = intPreferencesKey("max_connections")
        val MAX_CONCURRENT_DOWNLOADS = intPreferencesKey("max_concurrent_downloads")
        val SPEED_LIMIT_KBPS = intPreferencesKey("speed_limit_kbps")
        val WIFI_ONLY_DEFAULT = booleanPreferencesKey("wifi_only_default")
        val ADBLOCK_ENABLED = booleanPreferencesKey("adblock_enabled")
        val BLOCK_POPUPS = booleanPreferencesKey("block_popups")
        val BLOCKING_STRENGTH = stringPreferencesKey("blocking_strength")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val GITHUB_TOKEN = stringPreferencesKey("github_token")
        val CUSTOM_ADBLOCK_RULES = stringPreferencesKey("custom_adblock_rules")
        val OMNIBAR_POSITION = stringPreferencesKey("omnibar_position")
        val INCOGNITO_MEDIA_3P_COOKIES = booleanPreferencesKey("incognito_media_3p_cookies")
        val AUTO_DETECT_JSON_MEDIA = booleanPreferencesKey("auto_detect_json_media")
    }

    val settings: Flow<AppSettings> = context.settingsDataStore.data.map { prefs ->
        AppSettings(
            searchEngine = SearchEngineOption.fromId(prefs[Keys.SEARCH_ENGINE]),
            maxConnections = (prefs[Keys.MAX_CONNECTIONS] ?: 8).coerceIn(1, 16),
            maxConcurrentDownloads = (prefs[Keys.MAX_CONCURRENT_DOWNLOADS] ?: 2).coerceIn(1, 4),
            speedLimitKBps = (prefs[Keys.SPEED_LIMIT_KBPS] ?: 0).coerceAtLeast(0),
            wifiOnlyDefault = prefs[Keys.WIFI_ONLY_DEFAULT] ?: false,
            adBlockEnabled = prefs[Keys.ADBLOCK_ENABLED] ?: true,
            blockPopups = prefs[Keys.BLOCK_POPUPS] ?: true,
            blockingStrength = BlockingStrengthMode.fromId(prefs[Keys.BLOCKING_STRENGTH]),
            themeMode = ThemeMode.fromId(prefs[Keys.THEME_MODE]),
            githubToken = prefs[Keys.GITHUB_TOKEN].orEmpty(),
            customAdBlockRules = prefs[Keys.CUSTOM_ADBLOCK_RULES].orEmpty(),
            omnibarPosition = OmnibarPosition.fromId(prefs[Keys.OMNIBAR_POSITION]),
            incognitoAllowMediaThirdPartyCookies = prefs[Keys.INCOGNITO_MEDIA_3P_COOKIES] ?: true,
            autoDetectJsonMedia = prefs[Keys.AUTO_DETECT_JSON_MEDIA] ?: true
        )
    }

    suspend fun setSearchEngine(option: SearchEngineOption) {
        context.settingsDataStore.edit { it[Keys.SEARCH_ENGINE] = option.id }
    }

    suspend fun setMaxConnections(count: Int) {
        context.settingsDataStore.edit { it[Keys.MAX_CONNECTIONS] = count.coerceIn(1, 16) }
    }

    suspend fun setMaxConcurrentDownloads(count: Int) {
        context.settingsDataStore.edit { it[Keys.MAX_CONCURRENT_DOWNLOADS] = count.coerceIn(1, 4) }
    }

    suspend fun setSpeedLimitKBps(kbps: Int) {
        context.settingsDataStore.edit { it[Keys.SPEED_LIMIT_KBPS] = kbps.coerceAtLeast(0) }
    }

    suspend fun setWifiOnlyDefault(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.WIFI_ONLY_DEFAULT] = enabled }
    }

    suspend fun setAdBlockEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.ADBLOCK_ENABLED] = enabled }
    }

    suspend fun setBlockPopups(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.BLOCK_POPUPS] = enabled }
    }

    suspend fun setBlockingStrength(mode: BlockingStrengthMode) {
        context.settingsDataStore.edit { it[Keys.BLOCKING_STRENGTH] = mode.id }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.settingsDataStore.edit { it[Keys.THEME_MODE] = mode.id }
    }

    suspend fun setGithubToken(token: String) {
        context.settingsDataStore.edit { it[Keys.GITHUB_TOKEN] = token.trim() }
    }

    suspend fun setCustomAdBlockRules(rules: String) {
        context.settingsDataStore.edit { it[Keys.CUSTOM_ADBLOCK_RULES] = rules }
    }

    suspend fun setOmnibarPosition(position: OmnibarPosition) {
        context.settingsDataStore.edit { it[Keys.OMNIBAR_POSITION] = position.id }
    }

    suspend fun setIncognitoAllowMediaThirdPartyCookies(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.INCOGNITO_MEDIA_3P_COOKIES] = enabled }
    }

    suspend fun setAutoDetectJsonMedia(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_DETECT_JSON_MEDIA] = enabled }
    }
}
