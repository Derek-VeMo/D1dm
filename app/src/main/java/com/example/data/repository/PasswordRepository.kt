package com.example.data.repository

import com.example.data.local.db.PasswordDao
import com.example.data.local.db.PasswordEntity
import com.example.domain.model.PasswordItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class PasswordRepository(private val passwordDao: PasswordDao) {
    val allPasswords: Flow<List<PasswordItem>> =
        passwordDao.observePasswords().map { list -> list.map { it.toDomain() } }

    suspend fun savePassword(item: PasswordItem): Long {
        return passwordDao.insertPassword(PasswordEntity.fromDomain(item))
    }

    suspend fun deletePassword(id: Long) {
        passwordDao.deletePassword(id)
    }
}
