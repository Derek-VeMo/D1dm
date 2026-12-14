package com.example.data.repository

import com.example.data.local.db.PasswordDao
import com.example.data.local.db.PasswordEntity
import com.example.domain.model.PasswordItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.net.URI
import java.util.Locale

class PasswordRepository(private val passwordDao: PasswordDao) {
    val allPasswords: Flow<List<PasswordItem>> =
        passwordDao.observePasswords().map { list -> list.map { it.toDomain() } }

    suspend fun savePassword(item: PasswordItem): Long {
        return passwordDao.insertPassword(PasswordEntity.fromDomain(item))
    }

    suspend fun deletePassword(id: Long) {
        passwordDao.deletePassword(id)
    }

    suspend fun findMatchingCredentials(pageUrl: String): List<PasswordItem> {
        val currentHost = extractNormalizedHost(pageUrl) ?: return emptyList()
        val all = allPasswords.first()
        return all.filter { item ->
            val itemHost = extractNormalizedHost(item.url)
            itemHost != null && hostsMatch(currentHost, itemHost)
        }.sortedByDescending { it.updatedAt }
    }

    suspend fun saveOrUpdateCredential(
        pageUrl: String,
        siteTitle: String,
        username: String,
        password: String
    ): Long {
        val host = extractNormalizedHost(pageUrl) ?: pageUrl
        val cleanUrl = buildOriginUrl(pageUrl) ?: pageUrl
        val cleanSiteName = siteTitle
            .trim()
            .takeIf { it.isNotBlank() && !it.startsWith("http", ignoreCase = true) }
            ?.take(48)
            ?: host.removePrefix("www.").removePrefix("m.")

        val existing = findMatchingCredentials(pageUrl).firstOrNull {
            it.username.equals(username.trim(), ignoreCase = true)
        }

        val item = if (existing != null) {
            existing.copy(
                siteName = existing.siteName.ifBlank { cleanSiteName },
                url = existing.url.ifBlank { cleanUrl },
                username = username.trim().ifBlank { existing.username },
                password = password,
                updatedAt = System.currentTimeMillis()
            )
        } else {
            PasswordItem(
                siteName = cleanSiteName,
                url = cleanUrl,
                username = username.trim(),
                password = password,
                updatedAt = System.currentTimeMillis()
            )
        }
        return savePassword(item)
    }

    companion object {
        fun extractNormalizedHost(rawUrlOrHost: String): String? {
            val trimmed = rawUrlOrHost.trim()
            if (trimmed.isBlank()) return null
            val candidate = if ("://" in trimmed) trimmed else "https://$trimmed"
            val host = runCatching { URI(candidate).host }.getOrNull() ?: return null
            return host.lowercase(Locale.ROOT).trimEnd('.').ifBlank { null }
        }

        fun buildOriginUrl(rawUrl: String): String? {
            val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: "https"
            val host = uri.host ?: return null
            return "$scheme://$host"
        }

        fun hostsMatch(hostA: String, hostB: String): Boolean {
            val a = hostA.lowercase(Locale.ROOT).removePrefix("www.").removePrefix("m.")
            val b = hostB.lowercase(Locale.ROOT).removePrefix("www.").removePrefix("m.")
            if (a == b) return true
            if (a.endsWith(".$b") || b.endsWith(".$a")) return true
            val regA = registrableDomain(a)
            val regB = registrableDomain(b)
            return regA != null && regA == regB
        }

        private fun registrableDomain(host: String): String? {
            val parts = host.split('.').filter { it.isNotBlank() }
            if (parts.size < 2) return null
            val secondLevelSuffixes = setOf("co", "com", "org", "net", "edu", "gov", "gob")
            val lastTwo = parts.takeLast(2).joinToString(".")
            if (parts.size >= 3 && parts.last().length == 2 && parts[parts.size - 2] in secondLevelSuffixes) {
                return parts.takeLast(3).joinToString(".")
            }
            return lastTwo
        }
    }
}
