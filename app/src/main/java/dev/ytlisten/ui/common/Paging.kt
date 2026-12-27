package dev.ytlisten.ui.common

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import dev.ytlisten.core.Page
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val MAX_PAGES_PER_LOAD_MORE = 3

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

/** Skips empty and overlapping pages while their tokens advance, within one load's request budget. */
internal suspend fun <T> loadNextPages(
    items: List<T>,
    firstToken: Any,
    consumedPages: MutableSet<Any>,
    itemKey: (T) -> String,
    fetch: suspend (Any) -> Page<T>,
    onPage: (page: Page<T>, loadingMore: Boolean, pagingPaused: Boolean) -> Unit,
): Result<Unit> {
    var token = firstToken
    for (remaining in MAX_PAGES_PER_LOAD_MORE - 1 downTo 0) {
        val request = attempt { fetch(token) }
        currentCoroutineContext().ensureActive()
        val page = request.getOrElse { return Result.failure(it) }
        consumedPages += token
        val next = page.nextPage?.takeUnless { it in consumedPages }
        val merged = (items + page.items).distinctBy(itemKey)
        val canSkip = next != null && merged.size == items.size
        val paused = canSkip && remaining == 0
        // Publish the continuation after each success so a later failure leaves the exact token to retry.
        onPage(Page(merged, next), canSkip && !paused, paused)
        if (next == null || !canSkip || paused) break
        token = next
    }
    return Result.success(Unit)
}
