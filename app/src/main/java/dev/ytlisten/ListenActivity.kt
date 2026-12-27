package dev.ytlisten

import android.app.SearchManager
import android.content.ComponentName
import android.content.Intent
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.ytlisten.data.Engine
import dev.ytlisten.playback.PlaybackSearch
import dev.ytlisten.playback.PlaybackService
import dev.ytlisten.ui.YtListenRoot
import dev.ytlisten.update.UpdateNotifications
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import java.util.UUID

class ListenActivity : ComponentActivity() {
    /** Text shared into the app and not yet handled by the UI. */
    private var sharedText by mutableStateOf<String?>(null)
    /** A tap on an update notification that the UI hasn't routed yet. */
    private var updatesRequest by mutableStateOf<String?>(null)
    /** Set when launched from the home screen widget, to show Now playing. */
    private var openPlayer by mutableStateOf(false)
    private var searchBrowser: MediaBrowser? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        // The theme re-tints the bar icons once it knows whether it is light or dark.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        // A recreated activity still carries the old intent. Handle it only on a fresh launch.
        if (savedInstanceState == null) {
            sharedText = intent.sharedTextOrNull()
            updatesRequest = intent.updatesRequestOrNull()
            openPlayer = intent.wantsPlayer()
            handleMediaSearch(intent)
        }
        val container = (application as YtListenApp).container
        val updates = Engine.get(this).updates
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                updates.confirmations.filterNotNull().collect { confirmation ->
                    if (!isFinishing && !isDestroyed) {
                        updates.showConfirmation(confirmation) { startActivity(it) }
                    }
                }
            }
        }
        setContent {
            YtListenRoot(
                container,
                sharedText,
                onSharedTextConsumed = { sharedText = null },
                updatesRequest = updatesRequest,
                onUpdatesRequestRouted = { if (updatesRequest == it) updatesRequest = null },
                openPlayer = openPlayer,
                onOpenPlayerConsumed = { openPlayer = false },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleMediaSearch(intent)
        intent.sharedTextOrNull()?.let { sharedText = it }
        intent.updatesRequestOrNull()?.let { updatesRequest = it }
        if (intent.wantsPlayer()) openPlayer = true
    }

    /** Route phone voice intents through the same playFromSearch callback Android Auto uses. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun handleMediaSearch(intent: Intent) {
        if (intent.action != MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH ||
            intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        ) return
        val query = intent.getStringExtra(SearchManager.QUERY) ?: return
        val extras = Bundle()
        for (key in PlaybackSearch.intentKeys) {
            intent.getStringExtra(key)?.let { extras.putString(key, it) }
        }
        searchBrowser?.disconnect()
        lateinit var browser: MediaBrowser
        val callback = object : MediaBrowser.ConnectionCallback() {
            private fun release() {
                if (searchBrowser !== browser) return
                searchBrowser = null
                browser.disconnect()
            }

            override fun onConnectionFailed() = release()
            override fun onConnectionSuspended() = release()

            override fun onConnected() {
                if (searchBrowser !== browser) return
                try {
                    MediaController(this@ListenActivity, browser.sessionToken)
                        .transportControls.playFromSearch(query, extras)
                } finally {
                    release()
                }
            }
        }
        browser = MediaBrowser(this, ComponentName(this, PlaybackService::class.java), callback, null)
        searchBrowser = browser
        browser.connect()
    }

    override fun onDestroy() {
        searchBrowser?.disconnect()
        searchBrowser = null
        super.onDestroy()
    }

    private fun Intent.updatesRequestOrNull(): String? {
        if (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
        if (getStringExtra(UpdateNotifications.EXTRA_OPEN_SCREEN) != UpdateNotifications.OPEN_SETTINGS) return null
        return UUID.randomUUID().toString()
    }

    private fun Intent.wantsPlayer(): Boolean =
        action == ACTION_OPEN_PLAYER && flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0

    private fun Intent.sharedTextOrNull(): String? {
        if (action != Intent.ACTION_SEND) return null
        if (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
        return getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }
    }

    companion object {
        /** Opens Listen with Now playing showing (the home screen widget sends this). */
        const val ACTION_OPEN_PLAYER = "dev.ytlisten.action.OPEN_PLAYER"
    }
}
