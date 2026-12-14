package com.example.ui.passwords

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.repository.PasswordRepository
import com.example.domain.model.PasswordItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.security.SecureRandom

data class PasswordsUiState(
    val passwords: List<PasswordItem> = emptyList(),
    val searchQuery: String = "",
    val showAddEditDialog: Boolean = false,
    val editingPassword: PasswordItem? = null
) {
    val filteredPasswords: List<PasswordItem>
        get() {
            val q = searchQuery.trim().lowercase()
            if (q.isEmpty()) return passwords
            return passwords.filter {
                it.siteName.lowercase().contains(q) ||
                    it.url.lowercase().contains(q) ||
                    it.username.lowercase().contains(q)
            }
        }
}

class PasswordsViewModel(
    private val passwordRepository: PasswordRepository
) : ViewModel() {

    private val _searchQuery = MutableStateFlow("")
    private val _showDialog = MutableStateFlow(false)
    private val _editingItem = MutableStateFlow<PasswordItem?>(null)

    val uiState: StateFlow<PasswordsUiState> = combine(
        passwordRepository.allPasswords,
        _searchQuery,
        _showDialog,
        _editingItem
    ) { passwords, query, showDialog, editing ->
        PasswordsUiState(
            passwords = passwords,
            searchQuery = query,
            showAddEditDialog = showDialog,
            editingPassword = editing
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = PasswordsUiState()
    )

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun openAddDialog() {
        _editingItem.value = null
        _showDialog.value = true
    }

    fun openEditDialog(item: PasswordItem) {
        _editingItem.value = item
        _showDialog.value = true
    }

    fun closeDialog() {
        _showDialog.value = false
        _editingItem.value = null
    }

    fun savePassword(
        id: Long,
        siteName: String,
        url: String,
        username: String,
        password: String,
        notes: String
    ) {
        val cleanSite = siteName.trim().ifBlank { "Sitio web" }
        val cleanUrl = url.trim()
        val cleanUser = username.trim()
        val cleanPass = password.trim()
        if (cleanPass.isEmpty()) return

        viewModelScope.launch {
            val item = PasswordItem(
                id = id,
                siteName = cleanSite,
                url = if (cleanUrl.isNotBlank()) cleanUrl else "https://$cleanSite",
                username = cleanUser,
                password = cleanPass,
                notes = notes.trim(),
                updatedAt = System.currentTimeMillis()
            )
            passwordRepository.savePassword(item)
            closeDialog()
        }
    }

    fun deletePassword(id: Long) {
        viewModelScope.launch {
            passwordRepository.deletePassword(id)
        }
    }

    companion object {
        fun generateRandomPassword(
            length: Int = 16,
            useUpper: Boolean = true,
            useLower: Boolean = true,
            useNumbers: Boolean = true,
            useSymbols: Boolean = true
        ): String {
            val upperChars = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
            val lowerChars = "abcdefghijklmnopqrstuvwxyz"
            val numberChars = "0123456789"
            val symbolChars = "!@#$%^&*()_+-=[]{}|;:,.<>?"

            val sb = StringBuilder()
            val pool = StringBuilder()
            val random = SecureRandom()

            if (useUpper) {
                pool.append(upperChars)
                sb.append(upperChars[random.nextInt(upperChars.length)])
            }
            if (useLower) {
                pool.append(lowerChars)
                sb.append(lowerChars[random.nextInt(lowerChars.length)])
            }
            if (useNumbers) {
                pool.append(numberChars)
                sb.append(numberChars[random.nextInt(numberChars.length)])
            }
            if (useSymbols) {
                pool.append(symbolChars)
                sb.append(symbolChars[random.nextInt(symbolChars.length)])
            }

            if (pool.isEmpty()) {
                pool.append(lowerChars)
                sb.append(lowerChars[random.nextInt(lowerChars.length)])
            }

            val targetLen = length.coerceIn(8, 64)
            while (sb.length < targetLen) {
                sb.append(pool[random.nextInt(pool.length)])
            }

            return sb.toString().toList().shuffled(random).joinToString("")
        }

        fun factory(passwordRepository: PasswordRepository): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return PasswordsViewModel(passwordRepository) as T
                }
            }
    }
}
