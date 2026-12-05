package dev.ytlisten.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState

/** Runs [action] when the floating nav's [tab] is tapped while its root screen is already showing. */
@Composable
fun OnReselect(tab: Int, action: suspend () -> Unit) {
    val app = LocalApp.current
    val latest by rememberUpdatedState(action)
    LaunchedEffect(app, tab) {
        app.reselected.collect { if (it == tab) latest() }
    }
}
