package dev.ytlisten.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.ytlisten.BuildConfig
import dev.ytlisten.core.AppUpdate
import dev.ytlisten.core.Settings
import dev.ytlisten.core.UpdateState
import dev.ytlisten.core.SortOrder
import dev.ytlisten.core.Track
import dev.ytlisten.ui.common.AppViewModel
import dev.ytlisten.ui.common.UiDeps
import dev.ytlisten.ui.common.plural
import dev.ytlisten.ui.server.ServerStatus
import dev.ytlisten.ui.server.serverStatus
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

data class StorageSummary(val bytes: Long = 0, val downloaded: List<Track> = emptyList())

class SettingsViewModel(private val deps: UiDeps, private val app: AppViewModel) : ViewModel() {
    val update: StateFlow<UpdateState> = deps.updates.state
    val currentVersion: String = deps.updates.currentVersion

    init {
        // Opening Settings refreshes the update status quietly (no error toast if offline).
        viewModelScope.launch {
            val s = deps.settings.settings.first()
            if (s.autoCheckUpdates && effectiveRepo(s) != null && deps.updates.state.value == UpdateState.Idle) {
                runCatching { deps.updates.check(userInitiated = false) }
            }
        }
    }

    /** The repo updates come from: the user's choice, else the build default. */
    fun effectiveRepo(s: Settings): String? =
        s.updateRepo?.let(deps.updates::parseRepo) ?: BuildConfig.DEFAULT_UPDATE_REPO.takeIf { it.isNotBlank() }?.let(deps.updates::parseRepo)

    fun parseRepo(input: String): String? = deps.updates.parseRepo(input)

    fun setUpdateRepo(input: String) = app.perform("Couldn't save the repository") {
        val repo = input.trim().takeIf { it.isNotEmpty() }?.let { deps.updates.parseRepo(it) ?: return@perform }
        deps.settings.update { it.copy(updateRepo = repo) }
        deps.updates.dismiss()
        if (repo != null) deps.updates.check(userInitiated = true)
    }

    fun checkForUpdates() = app.perform("Couldn't check for updates") { deps.updates.check(userInitiated = true) }

    fun install(update: AppUpdate) = app.perform("Couldn't install the update") { deps.updates.downloadAndInstall(update) }

    fun dismissUpdate() = deps.updates.dismiss()

    val server: StateFlow<ServerStatus> = deps.serverStatus(viewModelScope)

    fun disconnectServer() = app.perform("Couldn't disconnect") {
        deps.navidrome.disconnect()
        app.message("Disconnected from the server")
    }

    val settings: StateFlow<Settings?> = deps.settings.settings
        .map<Settings, Settings?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val storage: StateFlow<StorageSummary> = combine(
        deps.library.storageUsed(),
        deps.library.tracks(SortOrder.RECENTLY_ADDED),
    ) { bytes, tracks ->
        StorageSummary(bytes, tracks.filter { it.fileSizeBytes > 0 || it.localPath != null })
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), StorageSummary())

    fun update(transform: (Settings) -> Settings) = app.perform("Couldn't save that setting") {
        deps.settings.update(transform)
    }

    /** Deletes downloaded audio; tracks stay in the library and stream until re-downloaded. */
    fun clearDownloads() {
        val doomed = storage.value.downloaded
        app.perform("Couldn't clear every download") {
            doomed.forEach { deps.library.clearDownload(it.id) }
            app.message("Cleared ${plural(doomed.size, "download")}")
        }
    }
}
