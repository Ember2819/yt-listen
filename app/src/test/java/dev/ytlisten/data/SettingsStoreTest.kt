package dev.ytlisten.data

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsStoreTest {
    @Test fun valuesSavedUnderAnOlderTypeFallBackWithoutCrashing() {
        val saved = preferencesOf(stringPreferencesKey("toggle") to "true", intPreferencesKey("amount") to 6)
        val toggle: Boolean? = saved.safe(booleanPreferencesKey("toggle"))
        val amount: Float? = saved.safe(floatPreferencesKey("amount"))
        assertNull(toggle)
        assertNull(amount)
        assertEquals("true", saved.safe(stringPreferencesKey("toggle")))
        assertEquals(6, saved.safe(intPreferencesKey("amount")))
    }

    @Test fun absentOrInvalidPinsDefaultToAnEmptyList() {
        assertTrue(readPinnedPlaylistIds(null).isEmpty())
        assertTrue(readPinnedPlaylistIds("").isEmpty())
        assertTrue(readPinnedPlaylistIds(" ,unknown,0,-1,9223372036854775808").isEmpty())
    }

    @Test fun pinParsingKeepsFirstOccurrencesInStoredOrder() {
        assertEquals(
            listOf(42L, 7L, Long.MAX_VALUE, 19L),
            readPinnedPlaylistIds("42, 7,42,bad,9223372036854775807,,19,7"),
        )
    }
}
