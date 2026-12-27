package dev.ytlisten.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsStoreTest {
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
