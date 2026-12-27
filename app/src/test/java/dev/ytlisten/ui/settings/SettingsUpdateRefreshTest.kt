package dev.ytlisten.ui.settings

import androidx.lifecycle.viewModelScope
import dev.ytlisten.core.Settings
import dev.ytlisten.core.UpdateManager
import dev.ytlisten.core.UpdateState
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.UiDeps
import dev.ytlisten.ui.preview.FakeContainer
import dev.ytlisten.ui.preview.PreviewUpdateManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsUpdateRefreshTest {
    private val release = PreviewUpdateManager.SAMPLE
    private val updates = RecordingUpdates()
    private lateinit var app: AppViewModel
    private lateinit var model: SettingsViewModel

    @Before fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After fun tearDown() {
        if (::model.isInitialized) model.viewModelScope.cancel()
        if (::app.isInitialized) app.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test fun notificationRefreshesAnIdleRetainedSettingsModel() = runTest {
        updates.state.value = UpdateState.Available(release)
        createModel()
        runCurrent()

        model.dismissUpdate()
        runCurrent()
        assertEquals(UpdateState.Idle, model.update.value)
        assertEquals(emptyList<Boolean>(), updates.checks)

        model.onUpdatesFocusRequested("notification")
        runCurrent()
        model.onUpdatesFocusRequested("notification")
        runCurrent()

        assertEquals(listOf(false), updates.checks)
    }

    @Test fun openingFromANotificationSharesTheInitialQuietCheck() = runTest {
        createModel(initialRequest = "initial")
        runCurrent()
        model.onUpdatesFocusRequested("initial")
        runCurrent()
        assertEquals(listOf(false), updates.checks)

        val complete = CompletableDeferred<Unit>()
        updates.finishCheck = { complete.await() }
        // The engine may have queued its check without publishing Checking yet.
        model.onUpdatesFocusRequested("second")
        model.onUpdatesFocusRequested("third")
        runCurrent()
        assertEquals(listOf(false, false), updates.checks)

        complete.complete(Unit)
        runCurrent()
        model.onUpdatesFocusRequested("third")
        runCurrent()
        assertEquals(listOf(false, false), updates.checks)
    }

    @Test fun notificationsRespectTheCurrentPreferenceAndPreserveNonIdleStates() = runTest {
        updates.state.value = UpdateState.Checking
        createModel()
        runCurrent()

        val states = listOf(
            UpdateState.Checking,
            UpdateState.UpToDate(123),
            UpdateState.Available(release),
            UpdateState.Downloading(release, 0.5f),
            UpdateState.ReadyToInstall(release, needsPermission = true),
            UpdateState.ReadyToInstall(release, needsPermission = false),
            UpdateState.Failed("Installation failed"),
        )
        states.forEachIndexed { index, state ->
            updates.state.value = state
            model.onUpdatesFocusRequested("notification-$index")
            runCurrent()
            assertEquals(state, model.update.value)
        }

        model.update { it.copy(autoCheckUpdates = false) }
        runCurrent()
        updates.state.value = UpdateState.Idle
        model.onUpdatesFocusRequested("automatic-disabled")
        runCurrent()
        assertEquals(emptyList<Boolean>(), updates.checks)
    }

    private fun createModel(initialRequest: String? = null) {
        val base = FakeContainer.create(empty = true, settings = Settings(updateRepo = "owner/repo"))
        val deps = UiDeps(base.settings, base.search, base.library, base.player, updates = updates)
        app = AppViewModel(deps)
        model = SettingsViewModel(deps, app, initialRequest)
    }

    private class RecordingUpdates : UpdateManager by PreviewUpdateManager() {
        override val state = MutableStateFlow<UpdateState>(UpdateState.Idle)
        val checks = mutableListOf<Boolean>()
        var finishCheck: suspend () -> Unit = {}

        override suspend fun check(userInitiated: Boolean) {
            checks += userInitiated
            finishCheck()
        }

        override fun dismiss() {
            state.value = UpdateState.Idle
        }
    }
}
