package dev.ytlisten.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import dev.ytlisten.ui.theme.LocalReduceMotion
import dev.ytlisten.ui.theme.Radius
import dev.ytlisten.ui.theme.Slate
import java.io.File

/** Thumbnails may be remote URLs or absolute file paths. */
fun artworkModel(source: String): Any {
    // Stored thumbnails use raw file paths, including Windows drive letters and spaces.
    val path = source.removePrefix("file://")
    return if (path.startsWith("/") || File(path).isAbsolute) File(path) else source
}

/** YouTube's 4:3 thumbnails carry black bars above and below a 16:9 picture. */
private fun isLetterboxed(source: String) = "/hqdefault" in source || "/sddefault" in source

@Composable
fun Artwork(
    source: String?,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(Radius.s),
    contentDescription: String? = null,
    fallback: ImageVector = Icons.Rounded.MusicNote,
    /** Zoom past letterbox bars; right for square or round frames, wrong for 16:9 ones. */
    trimLetterbox: Boolean = true,
) {
    val colors = Slate.colors
    val context = LocalPlatformContext.current
    var loaded by remember(source) { mutableStateOf(false) }
    Box(
        modifier
            .clip(shape)
            .background(colors.raised),
        contentAlignment = Alignment.Center,
    ) {
        if (!loaded) Icon(fallback, null, Modifier.fillMaxSize(0.36f), tint = colors.textTertiary)
        if (!source.isNullOrBlank()) {
            val still = LocalReduceMotion.current
            val request = remember(source, still, context) {
                ImageRequest.Builder(context).data(artworkModel(source)).crossfade(if (still) 0 else 140).build()
            }
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    if (trimLetterbox && isLetterboxed(source)) {
                        scaleX = 1.34f
                        scaleY = 1.34f
                    }
                },
                contentScale = ContentScale.Crop,
                onState = { loaded = it is AsyncImagePainter.State.Success },
            )
        }
    }
}

@Composable
fun Avatar(source: String?, modifier: Modifier = Modifier, contentDescription: String? = null) {
    Artwork(source, modifier, CircleShape, contentDescription, Icons.Rounded.Person, trimLetterbox = false)
}
