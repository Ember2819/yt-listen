package dev.ytlisten.data

import androidx.room.useWriterConnection
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import dev.ytlisten.core.ChannelItem
import dev.ytlisten.core.NavidromeId
import dev.ytlisten.core.VideoItem
import dev.ytlisten.extract.NavidromeAccount
import dev.ytlisten.platform.elapsedRealtime
import dev.ytlisten.ui.settings.SyncVisibility
import dev.ytlisten.ui.settings.qrSampleSize
import dev.ytlisten.ui.settings.readQrFile
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.time.ZonedDateTime
import javax.imageio.ImageIO
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Independent Room and DataStore directories, the real PR protocol and TCP, no external network. */
class DeviceSyncIntegrationTest {
    @get:Rule val folder = TemporaryFolder()
    private val first = VideoItem("testTrack01", "One", "Artist", null, 240, null)
    private val second = first.copy(id = "testTrack02", title = "Two")
    private val extra = first.copy(id = "testTrack03", title = "Three")
    private val now = ZonedDateTime.parse("2026-05-16T12:34:56Z")
    private val day = now.toLocalDate().toEpochDay()

    private suspend fun withDevices(count: Int, block: suspend (List<Engine>) -> Unit) {
        val devices = List(count) { Engine(folder.newFolder()) }
        try {
            withTimeout(60_000) { block(devices) }
        } finally {
            devices.forEach { it.shutdown() }
        }
    }

    private fun ip(text: String) = InetAddress.getByName(text) as Inet4Address

    private fun readCode(pairing: Pairing): Pairing {
        val qr = QRCodeWriter().encode(pairing.code(), BarcodeFormat.QR_CODE, 260, 260)
        val picture = BufferedImage(260, 260, BufferedImage.TYPE_INT_RGB)
        for (x in 0 until qr.width) for (y in 0 until qr.height) {
            picture.setRGB(x, y, if (qr[x, y]) 0 else 0xffffff)
        }
        val file = folder.newFile()
        assertTrue(ImageIO.write(picture, "png", file))
        return Pairing.parse(checkNotNull(readQrFile(file)))
    }

    private suspend fun exchange(host: Engine, scanner: Engine, viaImage: Boolean = false) = coroutineScope {
        // Exercise the QR parser with a real LAN address format. Bind the fixture strictly to loopback.
        val loopback = ip("127.0.0.1")
        ServerSocket(0, 1, loopback).use { server ->
            val pairing = Pairing(ip("192.168.1.90"), server.localPort)
            val scan = if (viaImage) readCode(pairing) else Pairing.parse(pairing.code())
            val listener = async(Dispatchers.IO) {
                server.soTimeout = 10_000
                server.accept().use { socket ->
                    socket.soTimeout = 10_000
                    val store = SyncStorage(host)
                    SyncProtocol(socket, pairing.secret).exchange(true, store::snapshot, store::receive)
                }
            }
            val client = async(Dispatchers.IO) {
                Socket(loopback, scan.port).use { socket ->
                    socket.soTimeout = 10_000
                    val store = SyncStorage(scanner)
                    SyncProtocol(socket, scan.secret).exchange(false, store::snapshot, store::receive)
                }
            }
            listener.await()
            client.await()
        }
    }

    private suspend fun Engine.listen(ms: Long) {
        library.markPlayed(first.id)
        library.recordPlay(first.id, first.title, first.channelName, day, library.captureListeningPlay())
        // A re-save starts after any prior reset. The real recorder drops the part before that instant.
        val start = elapsedRealtime()
        library.recordListening(first.id, first.title, first.channelName, ListeningInterval(start, start + ms, now))
    }

    private suspend fun Engine.download(): File {
        val file = storage.audioFile(first.id, "wav")
        file.parentFile.mkdirs()
        file.writeBytes(ByteArray(90) { it.toByte() })
        db.tracks().setState(first.id, "DOWNLOADING", 0f, null)
        assertEquals(1, db.tracks().markDone(first.id, file.absolutePath, file.length(), "test", "audio/wav"))
        return file
    }

    @Test fun qrRoundTripReversesAndRelaysWithoutDuplicatingPlaysOrDownloads() = runBlocking {
        withDevices(3) { (phone, desktop, laptop) ->
            val phoneList = phone.library.savePlaylist("Set", listOf(first, second), download = false)
            phone.library.setFavorite(first.id, true)
            phone.library.savePosition(first.id, 46_500)
            phone.library.saveChannel(ChannelItem("UC" + "a".repeat(22), "Channel", null), autoDownload = false)
            phone.library.addRecentSearch("private query")
            val local = phone.download()
            phone.listen(4_000)
            desktop.library.savePlaylist("Local", listOf(extra), download = false)
            val observed = async {
                desktop.library.track(first.id).first { it?.favorite == true }
            }
            exchange(desktop, phone, viaImage = true)
            assertEquals("One", observed.await()?.title)
            assertTrue(desktop.library.recentSearches().first().isEmpty())
            assertEquals("STREAMING", desktop.library.getEntity(first.id)?.downloadState)
            assertNull(desktop.library.getEntity(first.id)?.localPath)
            assertTrue(local.isFile)
            assertEquals(46_500L, desktop.library.getEntity(first.id)?.lastPositionMs)
            assertFalse(desktop.db.channels().all().single().autoDownload)
            val deskList = desktop.db.playlists().playlists().single { it.name == "Set" }
            assertEquals(listOf(first.id, second.id), desktop.library.playlistTrackIds(deskList.id))
            desktop.library.addToPlaylist(deskList.id, extra.id, 1)
            desktop.library.renamePlaylist(deskList.id, "Changed")
            desktop.library.renameTrack(first.id, "New title")
            desktop.library.setFavorite(first.id, false)
            desktop.listen(6_000)
            phone.listen(2_000)
            exchange(phone, desktop)
            assertEquals(listOf(first.id, extra.id, second.id), phone.library.playlistTrackIds(phoneList))
            exchange(laptop, desktop)
            exchange(phone, laptop)
            exchange(desktop, phone)
            for (device in listOf(phone, desktop, laptop)) {
                val track = checkNotNull(device.library.getEntity(first.id))
                assertEquals(3, track.playCount)
                assertEquals("New title", track.title)
                assertFalse(track.favorite)
                assertEquals(3, device.db.listening().all().single().plays)
                assertEquals(12_000L, device.db.listening().all().single().listenedMs)
                assertEquals(2, device.db.playlists().playlists().size)
            }
            assertEquals(local.absolutePath, phone.library.getEntity(first.id)?.localPath)
            assertTrue(local.isFile)
            desktop.library.removeTrack(first.id)
            phone.library.clearListeningStats()
            exchange(desktop, phone)
            exchange(laptop, phone)
            exchange(desktop, laptop)
            assertFalse(local.exists())
            for (device in listOf(phone, desktop, laptop)) {
                assertNull(device.library.getEntity(first.id))
                assertTrue(device.db.listening().all().isEmpty())
            }
            // An explicit new save wins over the deletion, but cannot revive an old play component.
            laptop.library.savePlaylist("Re-added", listOf(first), download = false)
            laptop.listen(500)
            exchange(phone, laptop)
            exchange(desktop, phone)
            assertEquals(1, desktop.library.getEntity(first.id)?.playCount)
            assertEquals(500L, desktop.db.listening().all().single().listenedMs)
        }
    }

    @Test fun repeatedSyncOfLargePlaylistsDoesNotRewriteAnUnchangedLibrary() = runBlocking {
        withDevices(2) { (one, two) ->
            val recordings = listOf(first) + List(1_200) { n ->
                first.copy(id = "bulkT" + n.toString().padStart(6, '0'), title = "Local recording $n")
            }
            one.library.savePlaylist("Field notes", recordings, download = false)
            one.listen(250)
            exchange(one, two)
            val list = two.db.playlists().playlists().single()
            assertEquals(recordings.map { it.id }, two.library.playlistTrackIds(list.id))
            assertEquals(recordings.size, two.db.tracks().all().size)
            suspend fun changes() = two.db.useWriterConnection { connection ->
                connection.usePrepared("SELECT total_changes()") { statement ->
                    check(statement.step())
                    statement.getLong(0)
                }
            }
            val writes = changes()
            exchange(two, one)
            assertEquals("An unchanged exchange wrote to SQLite", writes, changes())
            assertEquals(250L, two.db.listening().all().single().listenedMs)
        }
    }

    @Test fun exportedLibraryAndFreshSyncKeepPlaylistIdentityAndWriterContributions() = runBlocking {
        withDevices(2) { (left, right) ->
            left.library.savePlaylist("Morning", listOf(first, second), download = false)
            left.listen(100)
            val output = ByteArrayOutputStream().also { left.library.exportLibrary(it) }
            repeat(2) { right.library.importLibrary(output.toByteArray().inputStream(), null) }
            assertEquals(1, right.db.playlists().playlists().size)
            right.listen(900)
            exchange(left, right)
            exchange(right, left)
            assertEquals(1, left.db.playlists().playlists().size)
            assertEquals(2, left.library.getEntity(first.id)?.playCount)
            assertEquals(1_000L, left.db.listening().all().single().listenedMs)
            val old = SyncStorage(left).snapshot()
            val invalid = old.copy(tracks = old.tracks + old.tracks.first())
            val error = runCatching { SyncStorage(left).receive(invalid) }.exceptionOrNull()
            assertNotNull(error)
            assertEquals(old, SyncStorage(left).snapshot())
        }
    }

    @Test fun scopedAndLinkedSongsKeepAccountIdentityAndNeverSendCoverCredentials() = runBlocking {
        withDevices(2) { (left, right) ->
            val raw = "nd.song"
            val origin = "a".repeat(32)
            val scoped = checkNotNull(NavidromeId.of("song", origin))
            val other = checkNotNull(NavidromeId.of("song", "b".repeat(32)))
            val unsigned = first.copy(id = raw, thumbnailUrl = "https://server.invalid/cover?token=private")
            left.library.savePlaylist("Old", listOf(unsigned), download = false)
            left.db.tracks().linkServerTrack(raw, origin)
            right.library.savePlaylist("New", listOf(unsigned.copy(id = scoped), unsigned.copy(id = other)), download = false)
            left.library.setFavorite(raw, true)
            right.library.renameTrack(scoped, "Only A")
            val wire = SyncFormat.encode(SyncStorage(left).snapshot()).decodeToString()
            assertFalse(wire.contains("token=private"))
            exchange(left, right)
            assertEquals("Only A", left.library.getEntity(raw)?.title)
            assertNull(left.library.getEntity(scoped))
            assertTrue(right.library.getEntity(scoped)!!.favorite)
            assertFalse(right.library.getEntity(other)!!.favorite)
            right.library.removeTrack(scoped)
            exchange(right, left)
            assertNull(left.library.getEntity(raw))
            assertNotNull(left.library.getEntity(other))
        }
    }

    @Test fun linkingAfterTheFirstSyncSurvivesRelayPlayAndDeletion() = runBlocking {
        withDevices(3) { (phone, desktop, laptop) ->
            val raw = first.copy(id = "nd.old")
            val owner = NavidromeAccount("https://example.invalid", "user", "ignored", "private-token")
            val scoped = checkNotNull(NavidromeId.of("old", owner.origin))
            suspend fun play(device: Engine, id: String) = with(device.library) {
                markPlayed(id)
                recordPlay(id, raw.title, raw.channelName, day, captureListeningPlay())
            }
            phone.library.savePlaylist("Earlier", listOf(raw), download = false)
            repeat(5) { play(phone, raw.id) }
            exchange(phone, desktop)
            exchange(desktop, laptop)
            phone.navidromeStore.save(owner)
            phone.library.renameTrack(raw.id, "Renamed on phone")
            assertTrue(phone.library.linkServerTrack(raw.id, owner.server))
            play(phone, raw.id)
            play(desktop, raw.id)
            exchange(phone, desktop)
            exchange(desktop, laptop)
            repeat(2) { exchange(laptop, phone) }
            for (device in listOf(phone, desktop, laptop)) {
                val state = SyncStorage(device).snapshot()
                SyncFormat.checkFits(state)
                assertEquals(scoped, state.tracks.single().id)
                assertEquals("Renamed on phone", state.tracks.single().title)
                assertEquals(scoped, state.playlists.single().entries.single().id)
                assertEquals(7, state.totals().getValue(scoped to -1L).plays)
                assertEquals(7, state.totals().getValue(scoped to day).plays)
                assertEquals(7, device.db.listening().all().single().plays)
                assertEquals(owner.origin, device.db.tracks().all().single().legacyServerOrigin)
                assertFalse(SyncFormat.encode(state).decodeToString().contains("private-token"))
            }
            phone.library.removeTrack(raw.id)
            exchange(phone, desktop)
            exchange(desktop, laptop)
            exchange(laptop, phone)
            for (device in listOf(phone, desktop, laptop)) {
                assertTrue(device.db.tracks().all().isEmpty())
                assertTrue(device.db.playlists().refs().isEmpty())
                assertEquals(7, device.db.listening().all().single().plays)
            }
        }
    }

    @Test fun linkingThenDeletingBeforeNextScanCannotResurrectAnOldCopy() = runBlocking {
        withDevices(3) { (phone, desktop, relay) ->
            val raw = first.copy(id = "nd.gone")
            phone.library.savePlaylist("Old", listOf(raw), download = false)
            exchange(phone, desktop)
            val owner = NavidromeAccount("https://example.invalid", "user", "salt", "token")
            phone.navidromeStore.save(owner)
            assertTrue(phone.library.linkServerTrack(raw.id, owner.server))
            phone.library.removeTrack(raw.id)
            exchange(phone, relay)
            exchange(relay, desktop)
            exchange(desktop, phone)
            assertTrue(phone.db.tracks().all().isEmpty())
            assertTrue(desktop.db.tracks().all().isEmpty())
            assertTrue(relay.db.tracks().all().isEmpty())
        }
    }

    @Test fun differentServerSongWithSameRawIdDoesNotInheritLink() = runBlocking {
        withDevices(2) { (phone, desktop) ->
            val raw = first.copy(id = "nd.same")
            val owner = NavidromeAccount("https://example.invalid", "user", "salt", "token")
            phone.library.savePlaylist("On A", listOf(raw), download = false)
            phone.navidromeStore.save(owner)
            assertTrue(phone.library.linkServerTrack(raw.id, owner.server))
            desktop.library.savePlaylist("On B", listOf(raw.copy(title = "Unrelated")), download = false)
            exchange(phone, desktop)
            val local = desktop.db.tracks().get(raw.id)!!
            assertEquals("Unrelated", local.title)
            assertNull(local.legacyServerOrigin)
            assertEquals(2, desktop.db.tracks().all().size)
            assertEquals(owner.origin, phone.db.tracks().get(raw.id)?.legacyServerOrigin)
        }
    }

    @Test fun removingAnUnlinkedDuplicateNeverDeletesTheRetainedDownloadOrPlaylist() = runBlocking {
        for (removeFirst in listOf(false, true)) withDevices(2) { (phone, desktop) ->
            val raw = first.copy(id = "nd.alias")
            val owner = NavidromeAccount("https://example.invalid", "user", "salt", "token")
            val scoped = raw.copy(id = checkNotNull(NavidromeId.of("alias", owner.origin)))
            phone.library.savePlaylist("Both", listOf(raw, scoped), download = false)
            phone.library.savePlaylist("Keep", listOf(scoped), download = false)
            phone.navidromeStore.save(owner)
            exchange(phone, desktop)
            val saved = desktop.storage.audioFile(scoped.id, "wav")
            saved.parentFile.mkdirs()
            saved.writeBytes(byteArrayOf(5, 6, 7))
            desktop.db.tracks().setState(scoped.id, "DOWNLOADING", 0f, null)
            assertEquals(1, desktop.db.tracks().markDone(scoped.id, saved.absolutePath, saved.length(), "test", "audio/wav"))
            val both = desktop.db.playlists().playlists().single { it.name == "Both" }
            desktop.library.removeFromPlaylist(both.id, raw.id)
            if (removeFirst) desktop.library.removeTrack(raw.id)
            assertTrue(phone.library.linkServerTrack(raw.id, owner.server))
            if (!removeFirst) desktop.library.removeTrack(raw.id)
            exchange(phone, desktop)
            exchange(desktop, phone)
            for (device in listOf(phone, desktop)) {
                val state = SyncStorage(device).snapshot()
                assertEquals(scoped.id, state.tracks.single().id)
                assertEquals(2, state.playlists.size)
                state.playlists.forEach { assertEquals(scoped.id, it.entries.single().id) }
            }
            assertEquals("DONE", desktop.library.getEntity(scoped.id)?.downloadState)
            assertArrayEquals(byteArrayOf(5, 6, 7), saved.readBytes())
        }
    }

    @Test fun linkingDoesNotOverrideAnIndependentRenameFavouritePositionOrRemoval() = runBlocking {
        withDevices(2) { (phone, desktop) ->
            val raw = first.copy(id = "nd.old")
            val owner = NavidromeAccount("https://example.invalid", "user", "salt", "token")
            phone.library.savePlaylist("Before", listOf(raw), download = false)
            exchange(phone, desktop)
            val list = desktop.db.playlists().playlists().single()
            desktop.library.setFavorite(raw.id, true)
            desktop.library.renameTrack(raw.id, "New name")
            desktop.library.savePosition(raw.id, 44_000)
            desktop.library.removeFromPlaylist(list.id, raw.id)
            phone.navidromeStore.save(owner)
            assertTrue(phone.library.linkServerTrack(raw.id, owner.server))
            exchange(phone, desktop)
            for (device in listOf(phone, desktop)) {
                val snapshot = SyncStorage(device).snapshot()
                val copy = snapshot.tracks.single()
                assertTrue(copy.favorite)
                assertEquals("New name", copy.title)
                assertEquals(44_000, copy.lastPositionMs)
                assertTrue(snapshot.playlists.single().entries.isEmpty())
            }
        }
    }

    @Test fun compatibleRawCopiesAgreeOnIdentityBeforeLinkAndKeepDistinctPlayCounters() = runBlocking {
        withDevices(2) { (phone, desktop) ->
            val raw = first.copy(id = "nd.independent")
            val owner = NavidromeAccount("https://example.invalid", "user", "salt", "token")
            for ((index, device) in listOf(phone, desktop).withIndex()) {
                device.library.savePlaylist("Old $index", listOf(raw), download = false)
                val row = checkNotNull(device.db.tracks().get(raw.id))
                device.db.tracks().upsert(row.copy(addedAt = 100L + index, legacyMatchKey = null))
                repeat(index + 2) {
                    device.library.markPlayed(raw.id)
                    device.library.recordPlay(raw.id, raw.title, raw.channelName, day, device.library.captureListeningPlay())
                }
            }
            exchange(phone, desktop)
            assertEquals(phone.db.tracks().get(raw.id)?.oldSongKey(), desktop.db.tracks().get(raw.id)?.oldSongKey())
            val backup = ByteArrayOutputStream().also { desktop.library.exportLibrary(it) }.toByteArray()
            phone.navidromeStore.save(owner)
            assertTrue(phone.library.linkServerTrack(raw.id, owner.server))
            exchange(desktop, phone)
            desktop.library.importLibrary(backup.inputStream(), null)
            exchange(phone, desktop)
            for (device in listOf(phone, desktop)) {
                val state = SyncStorage(device).snapshot()
                val id = state.tracks.single().id
                assertEquals(owner.origin, NavidromeId.origin(id))
                assertEquals(5, state.totals().getValue(id to -1L).plays)
                assertEquals(5, state.totals().getValue(id to day).plays)
            }
        }
    }

    @Test fun correctingTheClockPreservesOrderingAndAllowsFutureSync() = runBlocking {
        withDevices(2) { (phone, desktop) ->
            phone.library.savePlaylist("Set", listOf(first, second), download = false)
            val future = System.currentTimeMillis() + 365L * 86_400_000
            val journal = phone.db.sync()
            val ahead = journal.tick().replaceRange(0, 13, future.toString())
            journal.mark(SyncMark(Field.FAVORITE, first.id, stamp = ahead))
            val later = journal.tick()
            journal.mark(SyncMark(Field.POSITION, first.id, stamp = later))
            journal.mark(SyncMark(Field.POSITION, second.id, stamp = later))
            val valid = SyncStorage(phone).snapshot()
            val older = valid.marks.single { it.field == Field.FAVORITE && it.id == first.id }.stamp
            val newer = valid.marks.single { it.field == Field.POSITION && it.id == first.id }.stamp
            assertTrue(newer > older && newer < ahead)
            assertEquals(newer, valid.marks.single { it.field == Field.POSITION && it.id == second.id }.stamp)
            // A slow clock looks just like a previously fast clock. Merely sending a snapshot
            // must not mutate the journal if the other device rejects this exchange.
            assertEquals(ahead, journal.stamp(Field.FAVORITE, first.id))
            assertEquals(later, journal.stamp(Field.POSITION, second.id))
            assertThrows(SyncClockException::class.java) {
                SyncFormat.validate(valid.copy(marks = listOf(SyncMark(Field.DELETE, first.id, stamp = ahead))))
            }
            assertEquals(ahead, journal.stamp(Field.FAVORITE, first.id))
            exchange(phone, desktop)
            assertEquals(2, desktop.db.tracks().all().size)
            assertTrue(journal.latest()!! < ahead)
        }
    }

    @Test fun hidingCancelsAcceptEvenWithoutAnotherFrameAndCodesExpire() = runBlocking {
        withDevices(1) { (device) ->
            val address = ip("127.0.0.1")
            val links = { listOf(LanLink(address, 8, "Test")) }
            val visibility = SyncVisibility(true)
            val port = CompletableDeferred<Int>()
            var visibleCode: String? = null
            val listener = async {
                visibility.whileVisible {
                    pairDevices(device, null, null, { code ->
                        visibleCode = code
                        if (code != null) port.complete(code.split(':')[3].toInt())
                    }, links)
                }
            }
            val opened = port.await()
            visibility.update(false)
            visibility.update(true)
            withTimeout(3_000) { listener.join() }
            assertTrue(listener.isCancelled)
            assertNull(visibleCode)
            assertThrows(java.io.IOException::class.java) { Socket(address, opened).close() }
            val expired = visibility.whileVisible {
                pairDevices(device, null, null, { visibleCode = it }, links, scanTimeoutMs = 100)
            }
            assertTrue(expired.orEmpty().contains("new code"))
            assertNull(visibleCode)
        }
    }

    @Test fun installationIdentitySurvivesReopenAndIsNotShared() = runBlocking {
        val home = folder.newFolder()
        suspend fun writer(directory: File): String {
            val engine = Engine(directory)
            return try { syncWriterId(engine) } finally { engine.shutdown() }
        }
        val original = writer(home)
        assertEquals(original, writer(home))
        assertNotEquals(original, writer(folder.newFolder()))
    }

    @Test fun selectionNeverFallsBackToAnotherInterfaceOrAReflectedAddress() {
        val wide = LanLink(ip("10.1.0.5"), 16, "wide")
        val narrow = LanLink(ip("10.1.10.5"), 24, "narrow")
        val links = listOf(wide, narrow)
        assertEquals(narrow, selectLink(links, null, ip("10.1.10.40")))
        assertEquals(wide, selectLink(links, null, ip("10.1.20.40")))
        assertEquals(wide, selectLink(links, "10.1.0.5", null))
        assertNull(selectLink(links, "10.2.1.5", null))
        for (address in listOf("10.1.10.5", "10.1.0.5", "127.0.0.1", "10.2.0.1", "224.0.0.1")) {
            assertNull(selectLink(links, null, ip(address)))
        }
        for (address in listOf("10.1.10.0", "10.1.10.255")) {
            assertFalse(sameSubnet(narrow.address, 24, ip(address)))
        }
        assertTrue(sameSubnet(ip("10.1.10.0"), 31, ip("10.1.10.1")))
        assertEquals(2, qrSampleSize(3840, 2160))
        assertThrows(IllegalArgumentException::class.java) { qrSampleSize(32768, 32768) }
    }

    @Test fun dismissingAListenerUnblocksAcceptAndRejectsLateSockets() = runBlocking {
        val sockets = PairingSockets()
        val server = sockets.own(ServerSocket(0, 1, ip("127.0.0.1")))
        val waiting = CompletableDeferred<Unit>()
        val listener = launch(Dispatchers.IO) {
            waiting.complete(Unit)
            assertThrows(SocketException::class.java) { server.accept() }
        }
        waiting.await()
        sockets.close()
        withTimeout(5_000) { listener.join() }
        val late = Socket()
        assertTrue(runCatching { sockets.own(late) }.isFailure)
        assertTrue(late.isClosed)
    }
}
