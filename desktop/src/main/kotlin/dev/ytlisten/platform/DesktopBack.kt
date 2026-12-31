@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.ytlisten.platform

import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

// Keep the experimental desktop event type out of the shared UI.
@JvmInline
internal value class BackProgress(val progress: Float)

@Composable
internal fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) =
    androidx.compose.ui.backhandler.BackHandler(enabled, onBack)

@Composable
internal fun PredictiveBackHandler(enabled: Boolean = true, onBack: suspend (Flow<BackProgress>) -> Unit) =
    androidx.compose.ui.backhandler.PredictiveBackHandler(enabled) { events ->
        onBack(events.map { BackProgress(it.progress) })
    }
