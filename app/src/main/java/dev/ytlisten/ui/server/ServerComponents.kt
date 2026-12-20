package dev.ytlisten.ui.server

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ytlisten.core.NavidromeServer
import dev.ytlisten.core.ServerAlbum
import dev.ytlisten.core.VideoItem
import dev.ytlisten.ui.common.LocalApp
import dev.ytlisten.ui.common.LocalDeps
import dev.ytlisten.ui.common.attempt
import dev.ytlisten.ui.common.formatDuration
import dev.ytlisten.ui.common.rememberHaptics
import dev.ytlisten.ui.components.Artwork
import dev.ytlisten.ui.components.CircleIconButton
import dev.ytlisten.ui.components.CircleSize
import dev.ytlisten.ui.components.Equalizer
import dev.ytlisten.ui.components.PillButton
import dev.ytlisten.ui.components.SectionHeader
import dev.ytlisten.ui.components.SlateSheet
import dev.ytlisten.ui.components.SlateTextField
import dev.ytlisten.ui.components.tappable
import dev.ytlisten.ui.theme.Radius
import dev.ytlisten.ui.theme.Slate
import kotlinx.coroutines.launch

/**
 * Signs in to a Navidrome (or other Subsonic) server. The password is only used to make the signing token; the
 * sheet stays open with the server's answer when that fails.
 */
@Composable
fun ConnectServerSheet(onDismiss: () -> Unit, onConnected: (NavidromeServer) -> Unit = {}) {
    val deps = LocalDeps.current
    val app = LocalApp.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    var url by rememberSaveable { mutableStateOf("") }
    var user by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val ready = url.isNotBlank() && user.isNotBlank() && password.isNotEmpty() && !working

    SlateSheet(onDismiss) { close ->
        fun connect() {
            if (!ready) return
            working = true
            error = null
            scope.launch {
                attempt { deps.navidrome.connect(url, user, password) }.fold(
                    onSuccess = { server ->
                        haptics.confirm()
                        close {
                            app.message("Connected to ${server.name}")
                            onConnected(server)
                        }
                    },
                    onFailure = {
                        haptics.longPress()
                        error = serverError(it)
                    },
                )
                working = false
            }
        }
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().imePadding().padding(bottom = 16.dp)) {
            SectionHeader("Connect a server")
            Text(
                "Stream your own music from Navidrome or any Subsonic server. Songs play straight from it, with nothing " +
                    "stored on this phone. Your password is never saved, only a token made from it.",
                Modifier.padding(horizontal = 20.dp),
                style = Slate.type.small,
                color = Slate.colors.textSecondary,
            )
            Spacer(Modifier.height(14.dp))
            val field = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp)
            SlateTextField(
                url, { url = it; error = null }, "Server address, e.g. music.example.com", field,
                leading = Icons.Rounded.Dns, imeAction = ImeAction.Next, keyboardType = KeyboardType.Uri, autoCorrect = false,
            )
            SlateTextField(
                user, { user = it; error = null }, "Username", field,
                leading = Icons.Rounded.Person, imeAction = ImeAction.Next, autoCorrect = false,
            )
            SlateTextField(
                password, { password = it; error = null }, "Password", field,
                leading = Icons.Rounded.Key, imeAction = ImeAction.Go, password = true, onSubmit = ::connect,
            )
            AnimatedVisibility(error != null) {
                Text(
                    error.orEmpty(),
                    Modifier.padding(horizontal = 22.dp, vertical = 6.dp),
                    style = Slate.type.small,
                    color = Slate.colors.danger,
                )
            }
            if (url.trim().startsWith("http://", ignoreCase = true)) {
                Text(
                    "Plain http:// is fine at home or over a VPN. Elsewhere, music and sign-in travel unencrypted.",
                    Modifier.padding(horizontal = 22.dp, vertical = 4.dp),
                    style = Slate.type.small,
                    color = Slate.colors.textTertiary,
                )
            }
            PillButton(
                if (working) "Connecting" else "Connect",
                ::connect,
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                enabled = ready,
                loading = working,
            )
        }
    }
}

/** A song on the server: square art, title, artist and length. */
@Composable
fun ServerSongRow(
    song: VideoItem,
    onClick: () -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
    isCurrent: Boolean = false,
    isPlaying: Boolean = false,
    number: Int? = null,
) {
    val colors = Slate.colors
    Row(
        modifier
            .fillMaxWidth()
            .tappable(onClick, onMore, scale = 0.98f, onLongClickLabel = "More options")
            .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            Artwork(song.thumbnailUrl, Modifier.fillMaxSize())
            if (isCurrent) {
                Box(
                    Modifier.fillMaxSize().background(colors.bg.copy(alpha = 0.66f), RoundedCornerShape(Radius.s)),
                    contentAlignment = Alignment.Center,
                ) { Equalizer(isPlaying, Modifier.semantics { contentDescription = "Now playing" }) }
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                song.title,
                style = Slate.type.bodyStrong,
                color = if (isCurrent) colors.accent else colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (number != null) {
                    Text("$number", style = Slate.type.monoSmall, color = colors.textTertiary)
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    song.channelName,
                    Modifier.weight(1f, fill = false),
                    style = Slate.type.small,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(8.dp))
                Text(formatDuration(song.durationSec), style = Slate.type.monoSmall, color = colors.textTertiary)
            }
        }
        Spacer(Modifier.width(6.dp))
        CircleIconButton(Icons.Rounded.MoreVert, "More options for ${song.title}", onMore, tint = colors.textTertiary, size = CircleSize.S, iconSize = 20.dp)
    }
}

/** An album as a square cover over its name and artist. */
@Composable
fun AlbumTile(album: ServerAlbum, onClick: () -> Unit, modifier: Modifier = Modifier, showArtist: Boolean = true) {
    Column(modifier.tappable(onClick, scale = 0.97f).padding(bottom = 6.dp)) {
        Artwork(album.coverUrl, Modifier.fillMaxWidth().aspectRatio(1f), RoundedCornerShape(Radius.l), contentDescription = null)
        Spacer(Modifier.height(8.dp))
        Text(album.name, style = Slate.type.bodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val detail = if (showArtist) album.artist else album.year?.toString() ?: "${album.songCount} songs"
        if (detail.isNotBlank()) {
            Text(detail, Modifier.padding(top = 2.dp), style = Slate.type.small, color = Slate.colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
