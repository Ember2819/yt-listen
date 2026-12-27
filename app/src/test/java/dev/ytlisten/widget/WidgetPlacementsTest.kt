package dev.ytlisten.widget

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WidgetPlacementsTest {
    @Test fun replacingTheLastWidgetRefreshesObservationEvenIfTheEmptyListIsConflated() = runTest {
        val placements = MutableStateFlow(WidgetPlacements().withIds(listOf(1)))
        val sessions = mutableListOf<Long?>()
        backgroundScope.launch { placements.activeSessions().toList(sessions) }
        runCurrent()
        val original = sessions.single()

        placements.value = placements.value.withIds(emptyList())
        placements.value = placements.value.withIds(listOf(2))
        runCurrent()

        assertEquals(2, sessions.size)
        assertEquals(placements.value.activeSession, sessions.last())
        assertNotEquals(original, sessions.last())
    }

    @Test fun addingAndRemovingOtherWidgetsKeepsOneSessionUntilTheLastIsRemoved() = runTest {
        val placements = MutableStateFlow(WidgetPlacements().withIds(listOf(1)))
        val sessions = mutableListOf<Long?>()
        backgroundScope.launch { placements.activeSessions().toList(sessions) }
        runCurrent()

        placements.value = placements.value.withIds(listOf(1, 2))
        runCurrent()
        placements.value = placements.value.withIds(listOf(2))
        runCurrent()
        assertEquals(placements.value.activeSession, sessions.single())

        placements.value = placements.value.withIds(emptyList())
        runCurrent()
        assertEquals(2, sessions.size)
        assertNull(sessions.last())
    }
}
