package dev.ytlisten.ui.search

import dev.ytlisten.platform.InputHints
import dev.ytlisten.ui.components.rememberAppearance
import dev.ytlisten.ui.components.appear
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Link
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import dev.ytlisten.ui.components.MinTouch
import dev.ytlisten.ui.components.tappable
import dev.ytlisten.ui.theme.Motion
import dev.ytlisten.platform.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.NorthWest
import androidx.compose.material.icons.rounded.PersonOutline
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import dev.ytlisten.platform.LocalPlatformContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ytlisten.core.ChannelItem
import dev.ytlisten.core.SearchFilter
import dev.ytlisten.core.SearchItem
import dev.ytlisten.core.VideoItem
import dev.ytlisten.extract.XLinks
import dev.ytlisten.ui.common.ClipboardMemory
import dev.ytlisten.ui.common.LocalApp
import dev.ytlisten.ui.common.LocalBottomInset
import dev.ytlisten.ui.common.LocalNav
import dev.ytlisten.ui.common.OnNearEnd
import dev.ytlisten.ui.common.OnReselect
import dev.ytlisten.ui.common.depsViewModel
import dev.ytlisten.ui.common.findSupportedLink
import dev.ytlisten.ui.common.formatCount
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.components.Chip
import dev.ytlisten.ui.components.ChannelRow
import dev.ytlisten.ui.components.EmptyState
import dev.ytlisten.ui.components.ErrorState
import dev.ytlisten.ui.components.Hairline
import dev.ytlisten.ui.components.InlineError
import dev.ytlisten.ui.components.SectionHeader
import dev.ytlisten.ui.components.SkeletonKind
import dev.ytlisten.ui.components.SkeletonRows
import dev.ytlisten.ui.components.PillButton
import dev.ytlisten.ui.components.CircleIconButton
import dev.ytlisten.ui.components.SlateTextField
import dev.ytlisten.ui.components.VideoActionsSheet
import dev.ytlisten.ui.components.VideoRow
import dev.ytlisten.ui.dither.Illustration
import dev.ytlisten.ui.dither.ditherScrollEdges
import dev.ytlisten.ui.theme.Slate

private enum class SearchMode { Idle, Suggesting, Results }

@Composable
fun SearchScreen() {
    val model = depsViewModel { deps, app -> SearchViewModel(deps, app) }
    val app = LocalApp.current
    val nav = LocalNav.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val field = remember { FocusRequester() }
    val focusRequest by app.searchFocus.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf<VideoItem?>(null) }

    LaunchedEffect(focusRequest) {
        if (focusRequest > model.handledFocus) {
            model.handledFocus = focusRequest
            field.requestFocus()
            keyboard?.show()
        }
    }

    val mode = when {
        model.query.isNotBlank() && model.query.trim() != model.submitted -> SearchMode.Suggesting
        model.submitted != null -> SearchMode.Results
        else -> SearchMode.Idle
    }

    BackHandler(enabled = model.query.isNotEmpty() || model.submitted != null) {
        focusManager.clearFocus()
        if (mode == SearchMode.Suggesting && model.submitted != null) model.revertQuery() else model.reset()
    }

    fun run(text: String) {
        focusManager.clearFocus()
        keyboard?.hide()
        when {
            text.isBlank() -> Unit
            // An account someone typed or went back to opens straight away; other links show what they lead to first.
            model.onX || text.startsWith(X_RECENT) -> model.xAccount(text)?.let(nav::openChannel)
                ?: if (findSupportedLink(text) != null) app.openLink(text)
                else app.message("X usernames are up to 15 letters, numbers and underscores")
            else -> model.submit(text)
        }
    }

    val ime = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
    val bottom = max(LocalBottomInset.current, ime)

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        SlateTextField(
            value = model.query,
            onValueChange = model::onQueryChange,
            placeholder = if (model.onX) "X username" else "Search or paste a link",
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp),
            leading = Icons.Rounded.Search,
            focusRequester = field,
            imeAction = ImeAction.Search,
            onSubmit = { run(model.query) },
            height = 50.dp,
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Chip("All", !model.onX && model.filter == SearchFilter.ALL, { model.selectFilter(SearchFilter.ALL) })
            Chip("Videos", !model.onX && model.filter == SearchFilter.VIDEOS, { model.selectFilter(SearchFilter.VIDEOS) })
            Chip("Channels", !model.onX && model.filter == SearchFilter.CHANNELS, { model.selectFilter(SearchFilter.CHANNELS) })
            Chip("X", model.onX, model::selectX)
        }
        Hairline()
        ClipboardBanner(onOpen = {
            focusManager.clearFocus()
            app.openLink(it)
        })
        val holder = rememberSaveableStateHolder()
        AnimatedContent(
            mode,
            Modifier.fillMaxSize(),
            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(90)) },
            label = "searchMode",
        ) { shown ->
            holder.SaveableStateProvider(shown) {
                when (shown) {
                    SearchMode.Idle -> Recents(model, bottom, ::run)
                    SearchMode.Suggesting -> Suggestions(model, bottom, ::run)
                    SearchMode.Results -> Results(model, bottom) { menu = it }
                }
            }
        }
    }
    menu?.let { VideoActionsSheet(it, onDismiss = { menu = null }) }
}

/** An X account is remembered by its address, which says less at a glance than its username. */
private fun recentLabel(text: String, onX: Boolean): String {
    if (!text.startsWith(X_RECENT)) return text
    val username = "@" + text.removePrefix(X_RECENT)
    return if (onX) username else "$username on X"
}

/** Tapping the Search tab again returns to the top of the list, and from there to the field. */
@Composable
private fun TopThenFocus(list: LazyListState) {
    val app = LocalApp.current
    OnReselect(1) {
        if (list.canScrollBackward) list.animateScrollToItem(0) else app.searchFocus.value += 1
    }
}

@Composable
private fun ClipboardBanner(onOpen: (String) -> Unit) {
    val context = LocalPlatformContext.current
    val focused = LocalWindowInfo.current.isWindowFocused
    var link by remember { mutableStateOf<String?>(null) }
    var shown by remember { mutableStateOf("") }
    LaunchedEffect(focused) { if (focused) link = ClipboardMemory.peek(context) }
    link?.let { shown = it }
    val colors = Slate.colors

    AnimatedVisibility(link != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        val shape = RoundedCornerShape(24.dp)
        Row(
            Modifier
                .padding(start = 16.dp, end = 16.dp, top = 12.dp)
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .clip(shape)
                .background(colors.surface),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.padding(start = 14.dp).size(36.dp).clip(CircleShape).background(colors.accentWash),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Link, null, Modifier.size(18.dp), tint = colors.accent)
            }
            Column(Modifier.weight(1f).padding(start = 12.dp, top = 12.dp, bottom = 12.dp)) {
                Text("Link on your clipboard", style = Slate.type.bodyStrong)
                Text(
                    shown.substringAfter("://").removePrefix("www."),
                    style = Slate.type.small,
                    color = colors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            PillButton("Open", {
                val target = shown
                ClipboardMemory.dismiss(target)
                link = null
                onOpen(target)
            })
            CircleIconButton(Icons.Rounded.Close, "Dismiss clipboard link", {
                ClipboardMemory.dismiss(shown)
                link = null
            }, tint = colors.textTertiary, iconSize = 18.dp)
        }
    }
}

@Composable
private fun Recents(model: SearchViewModel, bottom: Dp, onPick: (String) -> Unit) {
    val recents by model.recents.collectAsStateWithLifecycle()
    val state = rememberLazyListState()
    TopThenFocus(state)
    val colors = Slate.colors
    LazyColumn(Modifier.fillMaxSize().ditherScrollEdges(state), state, PaddingValues(bottom = bottom + 16.dp)) {
        val list = (recents ?: return@LazyColumn).let { all -> if (model.onX) all.filter { it.startsWith(X_RECENT) } else all }
        if (list.isEmpty()) {
            item(key = "empty") {
                if (model.onX) EmptyState(
                    Illustration.Search,
                    "Listen to someone on X",
                    "Enter a username to see their videos and past livestreams. ${InputHints.tap} the plus to keep the audio on this device.",
                    Modifier.padding(top = 20.dp),
                )
                else EmptyState(
                    Illustration.Search,
                    "Find something to hear",
                    "Search YouTube channels and videos, or paste a YouTube, Spotify, SoundCloud, Pandora or X link. ${InputHints.tap} the plus to keep the audio on this device.",
                    Modifier.padding(top = 20.dp),
                )
            }
        } else {
            item(key = "header") {
                SectionHeader("Recent", Modifier.padding(top = 6.dp), actionLabel = if (model.onX) null else "Clear", onAction = { model.clearRecents() })
            }
            items(list, key = { "recent:$it" }) { text ->
                Row(
                    Modifier
                        .animateItem()
                        .fillMaxWidth()
                        .padding(end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        Modifier
                            .weight(1f)
                            .heightIn(min = 50.dp)
                            .tappable({ onPick(text) }, scale = 0.98f)
                            .padding(start = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.History, null, Modifier.size(19.dp), tint = colors.textTertiary)
                        Spacer(Modifier.width(16.dp))
                        Text(recentLabel(text, model.onX), style = Slate.type.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    CircleIconButton(Icons.Rounded.NorthWest, "Edit this search", { model.onQueryChange(if (model.onX) text.removePrefix(X_RECENT) else "$text ") }, tint = colors.textTertiary, iconSize = 17.dp)
                    CircleIconButton(
                        Icons.Rounded.Close,
                        "Remove “${recentLabel(text, model.onX)}” from recent searches",
                        { model.removeRecent(text) },
                        tint = colors.textTertiary,
                        iconSize = 17.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun Suggestions(model: SearchViewModel, bottom: Dp, onPick: (String) -> Unit) {
    val suggestions = model.suggestions
    val colors = Slate.colors
    val typed = model.query.trim()
    val rows = remember(typed, suggestions) { (listOf(typed) + suggestions).filter { it.isNotEmpty() }.distinct() }
    val state = rememberLazyListState()
    TopThenFocus(state)
    // A bare word can be a username only once the X filter says so; an @ is worth offering either way.
    val username = if (model.onX || typed.startsWith("@")) XLinks.username(typed) else null
    LazyColumn(Modifier.fillMaxSize().ditherScrollEdges(state), state, PaddingValues(top = 6.dp, bottom = bottom + 16.dp)) {
        if (username != null) item(key = "x") {
            Row(
                Modifier
                    .animateItem()
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .tappable({ onPick(X_RECENT + username) }, scale = 0.98f)
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.PersonOutline, null, Modifier.size(19.dp), tint = colors.textTertiary)
                Spacer(Modifier.width(16.dp))
                Text("Open @$username on X", style = Slate.type.bodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (!model.onX) items(rows, key = { "search:$it" }) { text ->
            Row(
                Modifier
                    .animateItem()
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .tappable({ onPick(text) }, scale = 0.98f)
                    .padding(start = 20.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Search, null, Modifier.size(19.dp), tint = colors.textTertiary)
                Spacer(Modifier.width(16.dp))
                // What was typed stays quiet; the completion carries the weight.
                val label = remember(text, typed) {
                    buildAnnotatedString {
                        if (typed.isNotEmpty() && text.length > typed.length && text.startsWith(typed, ignoreCase = true)) {
                            withStyle(SpanStyle(color = colors.textSecondary)) { append(text.take(typed.length)) }
                            append(text.drop(typed.length))
                        } else append(text)
                    }
                }
                Text(label, Modifier.weight(1f), style = Slate.type.bodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
                CircleIconButton(Icons.Rounded.NorthWest, "Fill in $text", { model.onQueryChange("$text ") }, tint = colors.textTertiary, iconSize = 17.dp)
            }
        }
    }
}

@Composable
private fun Results(model: SearchViewModel, bottom: Dp, onMenu: (VideoItem) -> Unit) {
    val results = model.results
    // A fresh set of results cascades in.
    val appearance = rememberAppearance(model.submitted to results.loading)
    val state = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    val haptics = rememberHaptics()
    val savedIds by model.savedChannelIds.collectAsStateWithLifecycle()

    TopThenFocus(state)
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress }.collect { if (it) focusManager.clearFocus() }
    }
    // A fresh query or filter starts at the top.
    LaunchedEffect(results.loading) { if (results.loading) state.scrollToItem(0) }
    if (model.query.trim() == model.submitted && results.nextPage != null) {
        if (results.items.isEmpty()) {
            LaunchedEffect(results.nextPage) { model.loadMore() }
        } else {
            OnNearEnd(state, results.items.size) { model.loadMore() }
        }
    }

    LazyColumn(Modifier.fillMaxSize().ditherScrollEdges(state), state, PaddingValues(top = 4.dp, bottom = bottom + 16.dp)) {
        when {
            results.loading -> item(key = "loading") { SkeletonRows(SkeletonKind.Video, 8) }
            results.error != null -> item(key = "error") { ErrorState(results.error, model::retrySearch, Modifier.padding(top = 20.dp), "Search didn't go through") }
            results.items.isEmpty() && results.nextPage == null -> item(key = "none") {
                EmptyState(
                    Illustration.Search,
                    "No matches",
                    "Nothing came back for “${model.submitted}”. Try fewer words or another filter.",
                    Modifier.padding(top = 20.dp),
                )
            }
            else -> {
                items(results.items, key = { it.key }, contentType = { it is SearchItem.Video }) { item ->
                    val enter = Modifier.animateItem().appear(appearance, item.key)
                    when (item) {
                        is SearchItem.Video -> {
                            val app = LocalApp.current
                            VideoRow(
                                item.video,
                                onClick = { app.playNow(item.video) },
                                onLongClick = { onMenu(item.video) },
                                modifier = enter,
                            )
                        }
                        is SearchItem.Channel -> ChannelResult(
                            item.channel,
                            saved = savedIds?.contains(item.channel.id),
                            onSave = { model.saveChannel(item.channel) },
                            modifier = enter,
                        )
                    }
                }
                when {
                    results.loadingMore -> item(key = "more") { SkeletonRows(SkeletonKind.Video, 2) }
                    results.moreError != null -> item(key = "moreError") {
                        InlineError(results.moreError, { model.loadMore(manual = true) })
                    }
                    results.pagingPaused -> item(key = "continue") {
                        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                            PillButton("Load more", { model.loadMore(manual = true) })
                        }
                    }
                    results.items.isEmpty() -> item(key = "more") { SkeletonRows(SkeletonKind.Video, 2) }
                    results.nextPage == null -> item(key = "end") {
                        Text(
                            "End of results",
                            Modifier.fillMaxWidth().padding(24.dp),
                            style = Slate.type.small,
                            color = Slate.colors.textTertiary,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChannelResult(channel: ChannelItem, saved: Boolean?, onSave: () -> Unit, modifier: Modifier = Modifier) {
    val nav = LocalNav.current
    val subtitle = buildList {
        if (channel.subscriberCount >= 0) add("${formatCount(channel.subscriberCount)} subscribers")
        if (channel.videoCount >= 0) add("${formatCount(channel.videoCount)} videos")
    }.joinToString(" · ").ifEmpty { "Channel" }
    ChannelRow(channel.name, channel.avatarUrl, subtitle, { nav.openChannel(channel.id) }, modifier) {
        if (saved != null) {
            SaveChannelPill(saved, { if (saved) nav.openChannel(channel.id) else onSave() }, Modifier.padding(end = 6.dp))
        }
    }
}

/**
 * Save sits as a quiet tonal pill; once saved it drops back to a check and a word in the accent, with no fill,
 * so a row of results never shouts.
 */
@Composable
private fun SaveChannelPill(saved: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = Slate.colors
    val haptics = rememberHaptics()
    val fill by animateColorAsState(if (saved) Color.Transparent else colors.raised, label = "saveFill")
    val content by animateColorAsState(if (saved) colors.accent else colors.text, label = "saveText")
    Box(
        modifier
            .heightIn(min = MinTouch)
            .tappable({
                haptics.tick()
                onClick()
            }, scale = 0.94f, role = Role.Button, onClickLabel = if (saved) "Open channel" else "Save channel"),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .height(34.dp)
                .clip(CircleShape)
                .background(fill)
                .animateContentSize(Motion.springy())
                .padding(start = 12.dp, end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(if (saved) Icons.Rounded.Check else Icons.Rounded.Add, null, Modifier.size(16.dp), tint = content)
            Spacer(Modifier.width(6.dp))
            Text(if (saved) "Saved" else "Save", style = Slate.type.button, color = content, maxLines = 1)
        }
    }
}
