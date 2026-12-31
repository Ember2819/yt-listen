package dev.ytlisten.data

import dev.ytlisten.platform.PlatformContext
import dev.ytlisten.extract.ChainSearchRepository
import dev.ytlisten.extract.FreeLyricsRepository
import dev.ytlisten.extract.InvidiousBackend
import dev.ytlisten.extract.NavidromeBackend
import dev.ytlisten.extract.NavidromeStore
import dev.ytlisten.extract.SubsonicNavidromeRepository
import dev.ytlisten.extract.NewPipeBackend
import dev.ytlisten.extract.PipedBackend
import dev.ytlisten.extract.StreamResolver
import dev.ytlisten.extract.XBackend
import dev.ytlisten.extract.XClient
import dev.ytlisten.extract.YtDlpBackend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Repositories and caches have the same lifetime and account boundaries on both platforms. */
abstract class SharedEngine(val app: PlatformContext) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    abstract val db: AppDatabase
    abstract val settings: DataStoreSettingsRepository
    abstract val storage: Storage

    val newPipe: NewPipeBackend by lazy { NewPipeBackend() }
    val piped: PipedBackend by lazy { PipedBackend(app, settings) }
    val invidious: InvidiousBackend by lazy { InvidiousBackend(app) }
    val ytDlp: YtDlpBackend by lazy { YtDlpBackend(app) }
    val x: XClient by lazy { XClient() }
    val navidromeStore: NavidromeStore by lazy {
        NavidromeStore(
            app,
            legacySongIds = { origin -> db.tracks().legacyServerSongIds(origin) },
            legacyOrigin = { id -> db.tracks().legacyServerOrigin(id) },
        )
    }
    val navidromeBackend: NavidromeBackend by lazy { NavidromeBackend(navidromeStore) }
    val navidrome: SubsonicNavidromeRepository by lazy { SubsonicNavidromeRepository(navidromeStore) }
    val lyrics by lazy { FreeLyricsRepository(navidromeStore) }
    val resolver: StreamResolver by lazy { StreamResolver(settings, newPipe, piped, invidious, ytDlp, navidrome = navidromeBackend, x = XBackend(x), onChapters = chapters::remember) }
    val chapters: ChapterStore by lazy { ChapterStore(storage::chaptersFile) { id -> resolver.resolve(id, lastResort = false).chapters } }
    val search: ChainSearchRepository by lazy { ChainSearchRepository(newPipe, piped, invidious, resolver, x = x) }
}
