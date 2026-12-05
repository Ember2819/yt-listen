package dev.ytlisten

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.ytlisten.ui.YtListenRoot
import dev.ytlisten.update.UpdateNotifications

class MainActivity : ComponentActivity() {
    /** Text shared into the app and not yet handled by the UI. */
    private var sharedText by mutableStateOf<String?>(null)
    /** Set when launched from the update notification. */
    private var openSettings by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        // The theme re-tints the bar icons once it knows whether it is light or dark.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        // A recreated activity still carries the old intent; don't replay its share.
        if (savedInstanceState == null) {
            sharedText = intent.sharedTextOrNull()
            openSettings = intent.wantsSettings()
        }
        val container = (application as YtListenApp).container
        setContent {
            YtListenRoot(
                container,
                sharedText,
                onSharedTextConsumed = { sharedText = null },
                openSettings = openSettings,
                onOpenSettingsConsumed = { openSettings = false },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.sharedTextOrNull()?.let { sharedText = it }
        if (intent.wantsSettings()) openSettings = true
    }

    private fun Intent.wantsSettings(): Boolean =
        flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0 &&
            getStringExtra(UpdateNotifications.EXTRA_OPEN_SCREEN) == UpdateNotifications.OPEN_SETTINGS

    private fun Intent.sharedTextOrNull(): String? {
        if (action != Intent.ACTION_SEND) return null
        if (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
        return getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }
    }
}
