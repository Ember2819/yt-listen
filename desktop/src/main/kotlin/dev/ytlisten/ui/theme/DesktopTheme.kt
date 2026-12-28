package dev.ytlisten.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.delay

/** Follows the system while the window has focus. Compose itself only reads the setting once, and never on Linux. */
@Composable
internal fun rememberSystemDark(): Boolean {
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused) {
        if (!focused) return@LaunchedEffect
        // Whatever changed the setting may have only just handed focus back.
        delay(1_000)
        while (true) {
            DesktopAppearance.refresh()
            delay(30_000)
        }
    }
    return DesktopAppearance.current.dark
}

@Composable
internal fun rememberReduceMotion(): Boolean = DesktopAppearance.current.reduceMotion

/** Nothing to do: there are no system bars over a desktop window. */
@Composable
internal fun SystemBars(@Suppress("UNUSED_PARAMETER") darkTheme: Boolean) = Unit
