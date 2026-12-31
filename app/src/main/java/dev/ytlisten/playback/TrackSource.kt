package dev.ytlisten.playback

import android.os.Handler
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.CompositeMediaSource
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.TimelineWithUpdatedMediaItem
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import dev.ytlisten.core.SoundCloudId
import dev.ytlisten.core.XId
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Media sources for `ytlisten://track/<id>` items. YouTube audio and downloads are single files, which [files] plays
 * through [TrackResolver]. A SoundCloud track or a video on X may stream over HLS instead, which is only known once it is resolved.
 */
@UnstableApi
class TrackSourceFactory(
    private val files: MediaSource.Factory,
    private val hls: MediaSource.Factory,
    private val resolver: TrackResolver,
) : MediaSource.Factory {
    private val executor = Executors.newCachedThreadPool()

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val id = mediaItem.localConfiguration?.uri?.let(MediaItems::idFromUri)
        val serverSourceKey = mediaItem.serverSourceKey
        if (serverSourceKey != null) {
            return ServerTrackSource(files.createMediaSource(mediaItem), serverSourceKey, resolver.serverBuffers)
        }
        return if (id != null && (SoundCloudId.isTrack(id) || XId.isTrack(id))) ResolvedTrackSource(id, mediaItem, files, hls, resolver, executor)
        else files.createMediaSource(mediaItem)
    }

    override fun getSupportedTypes(): IntArray = files.supportedTypes

    override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider) = apply {
        files.setDrmSessionManagerProvider(provider)
        hls.setDrmSessionManagerProvider(provider)
    }

    override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy) = apply {
        files.setLoadErrorHandlingPolicy(policy)
        hls.setLoadErrorHandlingPolicy(policy)
    }
}

/** The resolver's remote session marker lives as long as Media3 can still play bytes from this source. */
@UnstableApi
private class ServerTrackSource(
    source: MediaSource,
    private val sourceKey: String,
    private val buffers: ServerBufferSessions,
) : WrappingMediaSource(source) {
    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod =
        super.createPeriod(id, allocator, startPositionUs).also { buffers.createPeriod(sourceKey) }

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        super.releasePeriod(mediaPeriod)
        buffers.releasePeriod(sourceKey)
    }
}

/** Resolves the track each time the player prepares it, then plays it from the source its stream needs. */
@UnstableApi
private class ResolvedTrackSource(
    private val id: String,
    private var item: MediaItem,
    private val files: MediaSource.Factory,
    private val hls: MediaSource.Factory,
    private val resolver: TrackResolver,
    private val executor: ExecutorService,
) : CompositeMediaSource<Unit>() {
    private var child: MediaSource? = null
    private var error: IOException? = null
    private var resolving: Future<*>? = null
    /** Tells a resolution that finishes late that the source was released (and maybe prepared again) meanwhile. */
    private var preparation = 0

    override fun prepareSourceInternal(mediaTransferListener: TransferListener?) {
        super.prepareSourceInternal(mediaTransferListener)
        val handler: Handler = Util.createHandlerForCurrentLooper()
        val current = ++preparation
        resolving = executor.submit {
            val result = runCatching { resolver.pin(id) }
            handler.post { if (current == preparation) onResolved(result) }
        }
    }

    private fun onResolved(result: Result<TrackResolver.Pinned>) {
        val pinned = result.getOrElse {
            error = it as? IOException ?: IOException(it.message ?: "Couldn't resolve audio stream", it)
            return
        }
        val source = if (pinned.isHls) hls.createMediaSource(item.buildUpon().setUri(pinned.uri).build()) else files.createMediaSource(item)
        child = source
        prepareChildSource(Unit, source)
    }

    override fun onChildSourceInfoRefreshed(childSourceId: Unit, mediaSource: MediaSource, newTimeline: Timeline) {
        refreshSourceInfo(TimelineWithUpdatedMediaItem(newTimeline, item))
    }

    override fun maybeThrowSourceInfoRefreshError() {
        error?.let { throw it }
        super.maybeThrowSourceInfoRefreshError()
    }

    override fun releaseSourceInternal() {
        preparation++
        resolving?.cancel(true)
        resolving = null
        super.releaseSourceInternal()
        child = null
        error = null
    }

    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod =
        checkNotNull(child).createPeriod(id, allocator, startPositionUs)

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        checkNotNull(child).releasePeriod(mediaPeriod)
    }

    override fun getMediaItem(): MediaItem = item

    override fun canUpdateMediaItem(mediaItem: MediaItem) = mediaItem.localConfiguration?.uri == item.localConfiguration?.uri

    override fun updateMediaItem(mediaItem: MediaItem) {
        item = mediaItem
    }
}
