package dev.ytlisten.data

import dev.ytlisten.core.NavidromeId
import java.util.UUID

/** Same creation time and ordinal on two pre-sync copies give the same playlist identity. */
internal fun legacyListId(createdAt: Long, ordinal: Int): String =
    UUID.nameUUIDFromBytes("listen:$createdAt:$ordinal".toByteArray()).toString()

/** The wire ID may differ from the stable local key used by downloads and the queue. */
internal fun TrackEntity.syncTrackId(): String {
    val origin = legacyServerOrigin ?: return id
    if (!NavidromeId.isLegacy(id)) return id
    return NavidromeId.of(id.removePrefix("nd."), origin) ?: id
}

internal suspend fun TrackDao.syncAliases(id: String): List<TrackEntity> {
    val origin = NavidromeId.origin(id)
    val legacy = origin?.let { NavidromeId.songId(id)?.let(NavidromeId::of) }
    return aliases(id, legacy, origin)
}

internal data class BackupPlays(val count: Int, val sources: Map<String, Int>)

/** A backup without provenance supplies a minimum total. Known writers never lose their counts. */
internal fun mergeBackupPlays(
    localCount: Int, localSources: Map<String, Int>, incomingCount: Int, incomingSources: Map<String, Int>,
): BackupPlays {
    val sources = localSources.toMutableMap()
    incomingSources.forEach { (writer, count) -> sources.merge(writer, count, ::maxOf) }
    val known = sources.values.sumOf(Int::toLong)
    val attributedBaseline = if (localSources.isEmpty() || incomingSources.isEmpty()) 0L else maxOf(
        localCount - localSources.values.sumOf(Int::toLong),
        incomingCount - incomingSources.values.sumOf(Int::toLong),
    )
    return BackupPlays(maxOf(localCount.toLong(), incomingCount.toLong(), known + attributedBaseline)
        .coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), sources)
}
