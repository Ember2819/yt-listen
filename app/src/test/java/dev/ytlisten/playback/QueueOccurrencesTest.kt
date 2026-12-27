package dev.ytlisten.playback

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class QueueOccurrencesTest {
    @Test fun editsRequireTheDisplayedOccurrencesInTheSameOrder() {
        fun signature(vararg ids: Long) = queueSignature(ids.size, ids::get)
        val seen = signature(1, 3, 4)
        assertArrayEquals(seen, signature(1, 3, 4))
        assertFalse(seen.contentEquals(signature(1, 3, 4, 5)))
        assertFalse(seen.contentEquals(signature(1, 4, 3)))
        assertFalse(seen.contentEquals(signature(1, 3, 4 + (1L shl 32))))
        assertNull(signature(1, 0, 4))
    }
}
