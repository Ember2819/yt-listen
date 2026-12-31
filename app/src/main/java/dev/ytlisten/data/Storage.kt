package dev.ytlisten.data

import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.SoundCloudId
import java.io.File

/** On-disk layout under the app's private files dir. */
class Storage internal constructor(filesDir: File) {
    val audioDir: File = File(filesDir, "audio")
    val thumbDir: File = File(filesDir, "thumbs")

    fun audioFile(id: String, ext: String) = File(audioDir, "$id.$ext")
    fun chaptersFile(id: String) = File(File(audioDir.parentFile, "chapters"), "$id.json")
    fun partFile(id: String) = File(audioDir, "$id.part")
    fun partMetaFile(id: String) = File(audioDir, "$id.part.json")
    fun thumbFile(id: String) = File(thumbDir, "$id.jpg")

    fun squareThumbFile(id: String): File {
        val legacyStem = "${id}_sq"
        // A provider that accepts the legacy stem can also use its file as another track's wide cover.
        // A .sq suffix is outside the supported track ID formats.
        return if (isSoundCloudOrNavidrome(legacyStem)) File(thumbDir, "$id.sq.jpg")
        else File(thumbDir, "$legacyStem.jpg")
    }

    /** Finds local artwork for playback and widgets. Older covers can still use their wide image offline. */
    internal fun cachedArtworkFile(id: String): File? {
        val square = squareThumbFile(id)
        if (square.isFile && square.length() > 0L) return square
        if (!isSoundCloudOrNavidrome(id)) return null
        val wide = thumbFile(id)
        if (!wide.isFile || wide.length() == 0L) return null
        // A lone song_sq.jpg may be the old square for song. Only fall back to it for song_sq
        // when the old cache also contains the matching second half of that track's pair.
        if (id.endsWith("_sq") && isSoundCloudOrNavidrome(id.dropLast(3)) &&
            !File(thumbDir, "${id}_sq.jpg").isFile
        ) return null
        return wide
    }

    private fun isSoundCloudOrNavidrome(id: String) = SoundCloudId.isTrack(id) || NavidromeId.isSong(id)

    /** Deletes the audio (any extension), partial download and thumbnails of [id]. Call off the main thread. */
    fun deleteAll(id: String) {
        deleteAudio(id)
        thumbFile(id).delete()
        squareThumbFile(id).delete()
    }

    /** Audio + partial files only; thumbnails stay so the library still looks right. */
    fun deleteAudio(id: String) {
        removeAudioFiles(id)
        chaptersFile(id).delete()
    }

    /** One directory scan covers old formats, range metadata and yt-dlp temporary files. */
    internal fun removeAudioFiles(id: String, keep: File? = null) {
        val prefix = "$id."
        val names = audioDir.list()
        if (names == null) {
            // Directly address the known partials if the directory can't be enumerated.
            partFile(id).takeUnless { it == keep }?.delete()
            partMetaFile(id).takeUnless { it == keep }?.delete()
            return
        }
        for (name in names) {
            if (name.startsWith(prefix) && name != keep?.name) File(audioDir, name).delete()
        }
    }

    fun deletePartial(id: String) {
        partFile(id).delete()
        partMetaFile(id).delete()
        val prefix = "$id.ytdlp"
        audioDir.list()?.forEach { name -> if (name.startsWith(prefix)) File(audioDir, name).delete() }
    }
}
