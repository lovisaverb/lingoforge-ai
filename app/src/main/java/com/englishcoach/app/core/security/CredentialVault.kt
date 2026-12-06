package com.englishcoach.app.core.security

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.englishcoach.app.core.model.ProviderId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface CredentialSlotState {
    data object Empty : CredentialSlotState
    data class Valid(val apiKey: String) : CredentialSlotState
    data class NeedsReentry(val reason: String) : CredentialSlotState
}

interface CredentialBackingStore {
    val entriesFlow: Flow<Map<String, String>>
    suspend fun put(key: String, value: String)
    suspend fun remove(key: String)
    suspend fun clearAll()
}

class DataStoreCredentialBackingStore(
    private val dataStore: DataStore<Preferences>
) : CredentialBackingStore {
    override val entriesFlow: Flow<Map<String, String>> = dataStore.data.map { prefs ->
        prefs.asMap().entries.mapNotNull { (k, v) ->
            (v as? String)?.let { k.name to it }
        }.toMap()
    }

    override suspend fun put(key: String, value: String) {
        val prefKey = stringPreferencesKey(key)
        dataStore.edit { it[prefKey] = value }
    }

    override suspend fun remove(key: String) {
        val prefKey = stringPreferencesKey(key)
        dataStore.edit { it.remove(prefKey) }
    }

    override suspend fun clearAll() {
        dataStore.edit { it.clear() }
    }

    companion object {
        fun createAndroid(context: Context): DataStoreCredentialBackingStore {
            val ds = PreferenceDataStoreFactory.create(
                produceFile = { context.preferencesDataStoreFile("api_keys") }
            )
            return DataStoreCredentialBackingStore(ds)
        }
    }
}

class InMemoryCredentialBackingStore : CredentialBackingStore {
    private val state = kotlinx.coroutines.flow.MutableStateFlow<Map<String, String>>(emptyMap())
    override val entriesFlow: Flow<Map<String, String>> = state

    override suspend fun put(key: String, value: String) {
        state.value = state.value + (key to value)
    }

    override suspend fun remove(key: String) {
        state.value = state.value - key
    }

    override suspend fun clearAll() {
        state.value = emptyMap()
    }
}

class CredentialVault(
    private val crypto: KeystoreCryptoEngine,
    private val store: CredentialBackingStore
) {
    private val mutex = Mutex()

    val isHardwareBackedDisplayOnly: Boolean
        get() = crypto.isHardwareBackedDisplayOnly

    fun observeAllStates(): Flow<Map<ProviderId, CredentialSlotState>> =
        store.entriesFlow.map { rawMap ->
            ProviderId.entries.associateWith { provider ->
                val encoded = rawMap[slotKey(provider)]
                if (encoded.isNullOrBlank()) {
                    CredentialSlotState.Empty
                } else {
                    crypto.decryptString(encoded).fold(
                        onSuccess = { key ->
                            if (key.isBlank()) CredentialSlotState.Empty
                            else CredentialSlotState.Valid(key)
                        },
                        onFailure = { err ->
                            CredentialSlotState.NeedsReentry(
                                err.message ?: "金鑰驗證失敗，請重新輸入此供應商 API Key"
                            )
                        }
                    )
                }
            }
        }

    suspend fun getSlotState(provider: ProviderId): CredentialSlotState =
        observeAllStates().first()[provider] ?: CredentialSlotState.Empty

    suspend fun saveKey(provider: ProviderId, apiKey: String) = mutex.withLock {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) {
            store.remove(slotKey(provider))
        } else {
            val encrypted = crypto.encryptString(trimmed)
            store.put(slotKey(provider), encrypted)
        }
    }

    suspend fun clearKey(provider: ProviderId) = mutex.withLock {
        store.remove(slotKey(provider))
    }

    suspend fun clearAll() = mutex.withLock {
        store.clearAll()
    }

    private fun slotKey(provider: ProviderId): String = "slot_${provider.name}"
}
