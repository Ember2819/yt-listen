package dev.ytlisten.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.SoundCloudId
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.Track
import dev.ytlisten.core.XId
import dev.ytlisten.data.Storage
import dev.ytlisten.data.TrackEntity
import dev.ytlisten.extract.YouTubeLinks
import java.io.FileNotFoundException

/**
 * MediaItems use a custom `ytlisten://track/<id>` URI. The service's ResolvingDataSource turns it into either the
 * local file (if downloaded) or a freshly resolved stream URL at load time, so playback never waits for downloads.
 */
object MediaItems {
    const val SCHEME = "ytlisten"
    const val EXTRA_DOWNLOADED = "downloaded"

    fun trackUri(id: String): Uri = Uri.parse("$SCHEME://track/$id")

    fun idFromUri(uri: Uri): String? = if (uri.scheme == SCHEME) uri.lastPathSegment else null

    /** Lightweight item sent by the controller; the service rebuilds it from the database. */
    fun forController(t: Track): MediaItem = MediaItem.Builder()
        .setMediaId(t.id)
        .setUri(trackUri(t.id))
        .setMediaMetadata(
            metadataBuilder(t.title, t.channelName, t.durationSec, t.thumbnailUrl?.takeUnless { NavidromeId.isSong(t.id) }?.let(Uri::parse))
                .setExtras(Bundle().apply { putBoolean(EXTRA_DOWNLOADED, t.downloadState == DownloadState.DONE) })
                .build(),
        )
        .build()

    /** Full item built in the service (call off the main thread: checks files). */
    fun fromEntity(context: Context, storage: Storage, e: TrackEntity): MediaItem {
        val downloaded = e.downloadedAudioPath() != null
        val artwork = when {
            storage.cachedArtworkFile(e.id) != null -> ArtworkProvider.uriFor(context, e.id)
            NavidromeId.isSong(e.id) -> null
            else -> e.thumbnailUrl?.let(Uri::parse)
        }
        return MediaItem.Builder()
            .setMediaId(e.id)
            .setUri(trackUri(e.id))
            .setMediaMetadata(
                metadataBuilder(e.title, e.channelName, e.durationSec, artwork)
                    .setExtras(Bundle().apply { putBoolean(EXTRA_DOWNLOADED, downloaded) })
                    .build(),
            )
            .build()
    }

    fun folder(id: String, title: String, mediaType: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false).setMediaType(mediaType).build(),
            )
            .build()

    private fun metadataBuilder(title: String, artist: String, durationSec: Long, artwork: Uri?) =
        MediaMetadata.Builder()
            .setTitle(title)
            .setDisplayTitle(title)
            .setArtist(artist)
            .setSubtitle(artist)
            .setArtworkUri(artwork)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .apply { if (durationSec > 0) setDurationMs(durationSec * 1000) }
}

/**
 * Read-only provider serving cached artwork (`content://<pkg>.artwork/<videoId>`), so out-of-process
 * media surfaces (Android Auto, Wear, SystemUI) can load artwork offline. Only exposes YouTube, SoundCloud, X and Navidrome artwork.
 */
class ArtworkProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Read-only")
        val id = uri.lastPathSegment?.takeIf { YouTubeLinks.isVideoId(it) || SoundCloudId.isTrack(it) || XId.isTrack(it) || NavidromeId.isSong(it) } ?: throw FileNotFoundException(uri.toString())
        val ctx = context ?: throw FileNotFoundException(uri.toString())
        val file = Storage(ctx.filesDir).cachedArtworkFile(id) ?: throw FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri) = "image/jpeg"
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0

    companion object {
        fun uriFor(context: Context, id: String): Uri = Uri.parse("content://${context.packageName}.artwork/$id")
    }
}
