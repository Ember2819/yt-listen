package dev.ytlisten.ui.preview

import dev.ytlisten.core.ChannelItem
import dev.ytlisten.core.DownloadState
import dev.ytlisten.core.Playlist
import dev.ytlisten.core.SavedChannel
import dev.ytlisten.core.Track
import dev.ytlisten.core.VideoItem
import dev.ytlisten.ui.common.asStreamTrack

/** Invented content for previews and engine-free development. */
object SampleData {
    val channels = listOf(
        ChannelItem("UCslowharbour000000000001", "Slow Harbour", null, 412_000, "Long, unhurried mixes for late work and longer drives. A new set every other Friday.", 186),
        ChannelItem("UCfieldnotes0000000000002", "Field Notes Radio", null, 88_500, "Recordings from quiet places, and the occasional interview about listening.", 94),
        ChannelItem("UCpixelarch00000000000003", "Pixel Archaeology", null, 1_240_000, "How old machines drew pictures with almost nothing.", 233),
        ChannelItem("UCnorthpiano0000000000004", "North Window Piano", null, 36_200, "Solo piano, one take, no edits.", 61),
        ChannelItem("UCtidetable00000000000005", "Tide Table", null, 5_900, "Tape loops and modular sketches.", 42),
    )

    private data class Seed(val id: String, val title: String, val channel: Int, val seconds: Long, val views: Long, val age: String)

    private val seeds = listOf(
        Seed("a1nightdriv", "Night Drive — ambient mix for late work", 0, 4382, 918_000, "3 days ago"),
        Seed("b2rainstati", "Rain on a station roof, 05:40", 1, 1820, 42_100, "1 week ago"),
        Seed("c3orderdith", "The ordered dither: how computers faked grey", 2, 1264, 1_800_000, "2 weeks ago"),
        Seed("d4etudewind", "Étude for an open window", 3, 247, 12_800, "5 days ago"),
        Seed("e5harbourlo", "Harbour loop no. 4 (reel to reel)", 4, 512, 3_400, "1 month ago"),
        Seed("f6longexpos", "Long exposure — two hours of slow synths", 0, 7415, 402_000, "1 month ago"),
        Seed("g7interview", "An hour with a lighthouse keeper", 1, 3606, 77_000, "2 months ago"),
        Seed("h8scanlines", "Scanlines, phosphor and the shape of a pixel", 2, 981, 640_000, "3 months ago"),
        Seed("i9nocturnes", "Three short nocturnes", 3, 418, 8_900, "3 months ago"),
        Seed("j10mossgarde", "Moss garden, morning", 1, 2711, 19_500, "4 months ago"),
        Seed("k11cityfloor", "City floor — late set", 0, 3255, 230_000, "5 months ago"),
        Seed("l12palettecy", "Palette cycling: animation without frames", 2, 1442, 2_100_000, "1 year ago"),
    )

    val livestream = VideoItem("onairstream", "Slow synths for a long evening", channels[0].name, channels[0].id, -1, null, 1_240, null, isLive = true)

    fun videos(art: (Int) -> String? = { null }): List<VideoItem> = seeds.mapIndexed { index, s ->
        VideoItem(s.id, s.title, channels[s.channel].name, channels[s.channel].id, s.seconds, art(index), s.views, s.age)
    }

    fun tracks(art: (Int) -> String? = { null }): List<Track> {
        val now = System.currentTimeMillis()
        return videos(art).take(9).mapIndexed { index, video ->
            val state = when (index) {
                3 -> DownloadState.DOWNLOADING
                4 -> DownloadState.QUEUED
                7 -> DownloadState.FAILED
                else -> DownloadState.DONE
            }
            video.asStreamTrack().copy(
                addedAt = now - index * 5_400_000L,
                downloadState = state,
                progress = if (state == DownloadState.DOWNLOADING) 0.42f else if (state == DownloadState.DONE) 1f else 0f,
                localPath = if (state == DownloadState.DONE) "/data/audio/${video.id}.m4a" else null,
                fileSizeBytes = if (state == DownloadState.DONE) video.durationSec * 16_000 else 0,
                errorMessage = if (state == DownloadState.FAILED) "No audio stream" else null,
                lastPlayedAt = if (index < 4) now - index * 86_400_000L else null,
                playCount = (9 - index) % 5,
                lastPositionMs = when (index) {
                    0 -> 1_620_000
                    2 -> 340_000
                    6 -> 2_400_000
                    else -> 0
                },
                favorite = index == 0 || index == 2 || index == 8,
                sourceUsed = if (state == DownloadState.DONE) "NewPipe" else null,
            )
        }
    }

    fun savedChannels(art: (Int) -> String? = { null }): List<SavedChannel> {
        val now = System.currentTimeMillis()
        return channels.take(4).mapIndexed { index, c ->
            SavedChannel(c.id, c.name, art(index), now - index * 86_400_000L, autoDownload = index == 0 || index == 2)
        }
    }

    fun playlists(tracks: List<Track>): List<Playlist> = listOf(
        Playlist(1, "Deep work", tracks.take(5).map { it.id }, System.currentTimeMillis()),
        Playlist(2, "Before sleep", listOf(tracks[1].id, tracks[6].id), System.currentTimeMillis()),
        Playlist(3, "Piano, quiet", emptyList(), System.currentTimeMillis()),
    )
}
