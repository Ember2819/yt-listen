package dev.ytlisten.ui.preview

import dev.ytlisten.core.AppUpdate
import dev.ytlisten.core.UpdateManager
import dev.ytlisten.core.UpdateState
import dev.ytlisten.update.parseGitHubRepo
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Updater fake for previews and fake-backed builds: walks through the states without touching the network. */
class PreviewUpdateManager(
    initial: UpdateState = UpdateState.Idle,
    override val currentVersion: String = "1.0.0",
    private val simulate: Boolean = false,
) : UpdateManager {
    private val _state = MutableStateFlow(initial)
    override val state: StateFlow<UpdateState> = _state

    override fun parseRepo(input: String): String? = parseGitHubRepo(input)

    override suspend fun check(userInitiated: Boolean) {
        _state.value = UpdateState.Checking
        if (simulate) delay(900)
        _state.value = UpdateState.Available(SAMPLE)
    }

    override suspend fun downloadAndInstall(update: AppUpdate) {
        for (i in 0..20) {
            _state.value = UpdateState.Downloading(update, i / 20f)
            if (simulate) delay(80)
        }
        _state.value = UpdateState.ReadyToInstall(update, needsPermission = true)
    }

    override fun dismiss() {
        _state.value = UpdateState.Idle
    }

    companion object {
        val SAMPLE = AppUpdate(
            versionName = "1.1.0",
            title = "Listen 1.1.0",
            notes = "### What's new\n- In-app updates from GitHub Releases\n- Faster search on slow networks\n\n### Fixes\n- Downloads resume after a reboot",
            publishedAt = 1_764_000_000_000,
            apkUrl = "https://github.com/owner/listen/releases/download/v1.1.0/listen-1.1.0-arm64-v8a.apk",
            apkSizeBytes = 24_800_000,
            htmlUrl = "https://github.com/owner/listen/releases/tag/v1.1.0",
        )
    }
}
