package com.leaseting.parkingterminal.data.auth.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * How often the stored session is decrypted. Every request the terminal sends
 * reads it for its token, and on a device each decryption is a Keystore round
 * trip.
 */
class EncryptedSessionStoreTest {

    private val cipher = CountingCipher()
    private val store = EncryptedSessionStore(
        dataStore = InMemoryDataStore(),
        cipher = cipher,
        json = Json { ignoreUnknownKeys = true; explicitNulls = false },
    )

    @Test
    fun `decrypts the stored session once however often it is read`() = runTest {
        store.save(ANA)

        repeat(5) { assertEquals(ANA, store.currentSession()) }

        assertEquals(1, cipher.decryptions)
    }

    @Test
    fun `reads the session saved last, not the one before it`() = runTest {
        store.save(ANA)
        store.currentSession()

        store.save(RICO)

        assertEquals(RICO, store.currentSession())
        assertEquals(2, cipher.decryptions)
    }

    @Test
    fun `has no session once cleared`() = runTest {
        store.save(ANA)
        store.currentSession()

        store.clear()

        assertNull(store.currentSession())
    }

    @Test
    fun `tries again after a session that would not decrypt`() = runTest {
        store.save(ANA)
        cipher.failNext = true

        assertNull(store.currentSession())
        assertEquals(ANA, store.currentSession())
        assertEquals(2, cipher.decryptions)
    }

    /**
     * Stands in for the Keystore. Like AES-GCM with a fresh IV, the same text
     * never seals to the same payload twice.
     */
    private class CountingCipher : SessionCipher(keyAlias = "test") {
        var decryptions = 0
        var failNext = false
        private var nonce = 0

        override fun encrypt(plainText: String): String = "${nonce++}:$plainText"

        override fun decrypt(cipherText: String): String? {
            decryptions++
            if (failNext) {
                failNext = false
                return null
            }
            return cipherText.substringAfter(':')
        }
    }

    private class InMemoryDataStore : DataStore<Preferences> {
        private val state = MutableStateFlow(emptyPreferences())

        override val data: Flow<Preferences> = state

        override suspend fun updateData(
            transform: suspend (t: Preferences) -> Preferences,
        ): Preferences = transform(state.value).also { state.value = it }
    }

    private companion object {
        val ANA = StoredSession("token-1", "user-1", "Ana Reyes", "ana@example.com")
        val RICO = StoredSession("token-2", "user-2", "Rico Delgado", "rico@example.com")
    }
}
