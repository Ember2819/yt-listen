package dev.ytlisten.extract

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChainTest {
    private class Named(override val name: String) : Backend

    private val backends = listOf(Named("slow"), Named("quick"))

    @Test fun aSlowBackendIsPassedOver() = runTest {
        val (value, from) = Chain.firstSuccess("test", backends, { 1_000L }) { if (it.name == "slow") awaitCancellation() else 7 }
        assertEquals(7, value)
        assertEquals("quick", from.name)
    }

    @Test fun theCallersOwnTimeoutEndsTheSearch() = runTest {
        val tried = ArrayList<String>()
        val result = withTimeoutOrNull(500) {
            Chain.firstSuccess("test", backends, { 1_000L }) { tried += it.name; awaitCancellation() }
        }
        assertNull(result)
        assertEquals(listOf("slow"), tried)
    }
}
