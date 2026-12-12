package com.englishcoach.app

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.englishcoach.app.core.model.DataCategory
import com.englishcoach.app.core.model.ProviderId
import com.englishcoach.app.core.security.AppPreferencesStore
import com.englishcoach.app.core.security.CredentialSlotState
import com.englishcoach.app.core.security.CredentialVault
import com.englishcoach.app.core.security.InMemoryCredentialBackingStore
import com.englishcoach.app.core.security.JvmTestAesGcmCipherProvider
import com.englishcoach.app.core.security.KeystoreCryptoEngine
import com.englishcoach.app.ui.settings.SettingsKeyManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class Plan0015SaveKeyGuardTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private fun newVault(): CredentialVault =
        CredentialVault(KeystoreCryptoEngine(JvmTestAesGcmCipherProvider()), InMemoryCredentialBackingStore())

    private fun newPrefs(scope: CoroutineScope): AppPreferencesStore {
        val dir = tmpDir.newFolder("prefs-${System.nanoTime()}")
        val ds = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { File(dir, "app_prefs.preferences_pb") }
        )
        return AppPreferencesStore(ds)
    }

    @Test
    fun saveApiKey_withBlankInput_returnsFalseAndPreservesExistingKey() = runBlocking {
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val vault = newVault()
            val prefs = newPrefs(ioScope)
            val manager = SettingsKeyManager(vault, prefs, ioScope)

            assertTrue(manager.saveApiKey(ProviderId.XAI, "xai-aaaaaaaaaaaa1111"))
            manager.awaitPendingOperations()
            assertEquals(CredentialSlotState.Valid("xai-aaaaaaaaaaaa1111"), vault.getSlotState(ProviderId.XAI))

            val savedBlank = manager.saveApiKey(ProviderId.XAI, "   ")
            manager.awaitPendingOperations()
            assertFalse(savedBlank)
            assertTrue(manager.keySaveMessage.value?.contains("請先輸入金鑰") == true)
            assertEquals(CredentialSlotState.Valid("xai-aaaaaaaaaaaa1111"), vault.getSlotState(ProviderId.XAI))
            assertNull(manager.pendingKeyChange.value)
        } finally {
            ioScope.cancel()
        }
    }

    @Test
    fun saveApiKey_whenEmpty_savesKeyAndGrantsConsentWithoutUndoBanner() = runBlocking {
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val vault = newVault()
            val prefs = newPrefs(ioScope)
            val manager = SettingsKeyManager(vault, prefs, ioScope)

            assertTrue(vault.getSlotState(ProviderId.OPENAI) is CredentialSlotState.Empty)
            assertTrue(manager.saveApiKey(ProviderId.OPENAI, "  sk-aaaaaaaaaaaa1111  "))
            manager.awaitPendingOperations()

            assertEquals(CredentialSlotState.Valid("sk-aaaaaaaaaaaa1111"), vault.getSlotState(ProviderId.OPENAI))
            assertTrue(prefs.current().isDataAuthorized(ProviderId.OPENAI, DataCategory.CHAT_TEXT))
            assertNull(manager.pendingKeyChange.value)
        } finally {
            ioScope.cancel()
        }
    }

    @Test
    fun deleteApiKey_clearsOnlyTargetProviderAndLeavesOtherProvidersUntouched() = runBlocking {
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val vault = newVault()
            val prefs = newPrefs(ioScope)
            val manager = SettingsKeyManager(vault, prefs, ioScope)

            manager.saveApiKey(ProviderId.XAI, "xai-aaaaaaaaaaaa1111")
            manager.saveApiKey(ProviderId.DEEPSEEK, "sk-bbbbbbbbbbbb2222")
            manager.awaitPendingOperations()

            manager.deleteApiKey(ProviderId.XAI)
            manager.awaitPendingOperations()

            assertTrue(vault.getSlotState(ProviderId.XAI) is CredentialSlotState.Empty)
            assertEquals(CredentialSlotState.Valid("sk-bbbbbbbbbbbb2222"), vault.getSlotState(ProviderId.DEEPSEEK))
            assertEquals("已刪除 Grok 金鑰", manager.keySaveMessage.value)
        } finally {
            ioScope.cancel()
        }
    }

    @Test
    fun deleteApiKey_thenUndoRestoresOldKeyAndConsent_andClearMakesUndoNoOp() = runBlocking {
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val vault = newVault()
            val prefs = newPrefs(ioScope)
            val manager = SettingsKeyManager(vault, prefs, ioScope)

            manager.saveApiKey(ProviderId.FISH_AUDIO, "sk-aaaaaaaaaaaa1111")
            manager.awaitPendingOperations()
            prefs.setDataCategoryConsent(ProviderId.FISH_AUDIO, DataCategory.CLOUD_TTS, false)

            manager.deleteApiKey(ProviderId.FISH_AUDIO)
            manager.awaitPendingOperations()
            assertTrue(vault.getSlotState(ProviderId.FISH_AUDIO) is CredentialSlotState.Empty)
            assertEquals("已刪除 Fish Audio 金鑰", manager.pendingKeyChange.value?.snackbarMessage)

            manager.undoKeyChange()
            manager.awaitPendingOperations()
            assertEquals(CredentialSlotState.Valid("sk-aaaaaaaaaaaa1111"), vault.getSlotState(ProviderId.FISH_AUDIO))
            assertTrue(prefs.current().isDataAuthorized(ProviderId.FISH_AUDIO, DataCategory.CLOUD_TTS))
            assertNull(manager.pendingKeyChange.value)

            // Delete again, clear pending undo (e.g. snackbar dismissed / left screen), then undo -> no-op
            manager.deleteApiKey(ProviderId.FISH_AUDIO)
            manager.awaitPendingOperations()
            manager.clearPendingKeyChange()
            assertNull(manager.pendingKeyChange.value)

            manager.undoKeyChange()
            manager.awaitPendingOperations()
            assertTrue(vault.getSlotState(ProviderId.FISH_AUDIO) is CredentialSlotState.Empty)
        } finally {
            ioScope.cancel()
        }
    }

    @Test
    fun replaceExistingKey_thenUndoRestoresPreviousKey() = runBlocking {
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val vault = newVault()
            val prefs = newPrefs(ioScope)
            val manager = SettingsKeyManager(vault, prefs, ioScope)

            manager.saveApiKey(ProviderId.XAI, "xai-aaaaaaaaaaaa1111")
            manager.awaitPendingOperations()

            assertTrue(manager.saveApiKey(ProviderId.XAI, "xai-bbbbbbbbbbbb2222"))
            manager.awaitPendingOperations()
            assertEquals(CredentialSlotState.Valid("xai-bbbbbbbbbbbb2222"), vault.getSlotState(ProviderId.XAI))
            assertEquals("已換成新的 Grok 金鑰", manager.pendingKeyChange.value?.snackbarMessage)

            manager.undoKeyChange()
            manager.awaitPendingOperations()
            assertEquals(CredentialSlotState.Valid("xai-aaaaaaaaaaaa1111"), vault.getSlotState(ProviderId.XAI))
            assertNull(manager.pendingKeyChange.value)
        } finally {
            ioScope.cancel()
        }
    }
}
