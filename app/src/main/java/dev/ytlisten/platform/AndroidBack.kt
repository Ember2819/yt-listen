package dev.ytlisten.platform

import androidx.activity.BackEventCompat
import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.Flow

@Composable
internal fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) =
    androidx.activity.compose.BackHandler(enabled, onBack)

@Composable
internal fun PredictiveBackHandler(enabled: Boolean = true, onBack: suspend (Flow<BackEventCompat>) -> Unit) =
    androidx.activity.compose.PredictiveBackHandler(enabled, onBack)
