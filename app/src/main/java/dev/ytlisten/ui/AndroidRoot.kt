package dev.ytlisten.ui

import android.Manifest
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ytlisten.core.AppContainer
import dev.ytlisten.ui.common.LocalApp
import dev.ytlisten.ui.common.NotificationPermission
import dev.ytlisten.ui.common.toUiDeps
import dev.ytlisten.ui.components.PillButton
import dev.ytlisten.ui.components.PillStyle
import dev.ytlisten.ui.components.SlateSheet
import dev.ytlisten.ui.dither.DitherIllustration
import dev.ytlisten.ui.dither.Illustration
import dev.ytlisten.ui.theme.Slate
import kotlinx.coroutines.flow.first

/** Entry composable. */
@Composable
fun YtListenRoot(
    container: AppContainer,
    sharedText: String? = null,
    onSharedTextConsumed: () -> Unit = {},
    updatesRequest: String? = null,
    onUpdatesRequestRouted: (String) -> Unit = {},
    openPlayer: Boolean = false,
    onOpenPlayerConsumed: () -> Unit = {},
) {
    val deps = remember(container) { container.toUiDeps() }
    ListenApp(deps, sharedText, onSharedTextConsumed, updatesRequest, onUpdatesRequestRouted, openPlayer = openPlayer, onOpenPlayerConsumed = onOpenPlayerConsumed)
}

@Composable
internal fun keepDockVisible(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var exploring by remember { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { exploring = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    return exploring
}

/** Explains why notifications matter the first time something is added or played. */
@Composable
@Suppress("UNUSED_PARAMETER")
internal fun PlatformEffects(onTab: (Int) -> Unit, onPlayer: () -> Unit) {
    val app = LocalApp.current
    val context = LocalContext.current
    val wanted by app.wantsNotifications.collectAsStateWithLifecycle()
    var visible by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    LaunchedEffect(wanted) {
        if (!wanted) return@LaunchedEffect
        if (NotificationPermission.relevant && !NotificationPermission.granted(context) && !NotificationPermission.asked(context)) {
            visible = true
        }
        app.notificationsHandled()
    }
    if (!visible) return

    fun done() {
        NotificationPermission.markAsked(context)
        visible = false
    }
    SlateSheet(::done) { close ->
        Column(
            Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 24.dp).padding(top = 8.dp, bottom = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            DitherIllustration(Illustration.Wave, size = 104.dp)
            Spacer(Modifier.height(18.dp))
            Text("Controls where you need them", style = Slate.type.headline, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text(
                "Allow notifications to pause and skip from the lock screen and to follow downloads while the app is closed.",
                style = Slate.type.body,
                color = Slate.colors.textSecondary,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(Modifier.height(22.dp))
            PillButton("Allow notifications", {
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                NotificationPermission.markAsked(context)
                close { done() }
            }, Modifier.fillMaxWidth())
            PillButton("Not now", { close { done() } }, Modifier.fillMaxWidth().padding(top = 6.dp), PillStyle.Ghost)
        }
    }
}
