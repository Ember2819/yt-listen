package dev.ytlisten.ui.common

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

/** Infinite scroll: asks for the next page when the end of the list is close. */
@Composable
fun OnNearEnd(state: LazyListState, itemCount: Int, buffer: Int = 6, action: () -> Unit) {
    val near by remember(state, buffer) {
        derivedStateOf {
            val info = state.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: return@derivedStateOf false
            last >= info.totalItemsCount - 1 - buffer
        }
    }
    val latest by rememberUpdatedState(action)
    LaunchedEffect(near, itemCount) { if (near) latest() }
}
