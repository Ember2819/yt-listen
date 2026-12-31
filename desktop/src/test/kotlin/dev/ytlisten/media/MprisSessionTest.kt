package dev.ytlisten.media

import dev.ytlisten.core.RepeatMode
import dev.ytlisten.data.Engine
import dev.ytlisten.data.PlaybackSnapshot
import dev.ytlisten.data.QueuedStream
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBus
import org.freedesktop.dbus.interfaces.Introspectable
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.types.Variant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MprisSessionTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun exportsRealPlayerOnPrivateSessionBus() = runBlocking {
        // dbus-run-session -- env LISTEN_TEST_MPRIS=1 ./gradlew :desktop:test --tests '*MprisSessionTest'
        assumeTrue(System.getenv("LISTEN_TEST_MPRIS") == "1" && !System.getenv("DBUS_SESSION_BUS_ADDRESS").isNullOrBlank())
        val engine = Engine(folder.newFolder())
        try {
            withTimeout(15_000) { verifySession(engine) }
        } finally {
            engine.shutdown()
        }
    }

    private suspend fun verifySession(engine: Engine) = coroutineScope {
        val id = "videoFile01"
        engine.playbackState.save(PlaybackSnapshot(
            queueIds = listOf(id, id),
            index = 0,
            positionMs = 1_000,
            shuffle = false,
            repeat = RepeatMode.OFF,
            speed = 1f,
            streams = mapOf(id to QueuedStream("Bus fixture", "Fixture artist", 120)),
        ))
        val player = engine.player
        player.state.first { it.current != null }
        val calls = Channel<String>(Channel.UNLIMITED)
        val session = launch {
            serveMediaControls(player, { calls.trySend("raise") }, { calls.trySend("quit") }, { calls.trySend(it) })
        }
        DBusConnectionBuilder.forSessionBus().withShared(false).build().use { bus ->
            val daemon = bus.getRemoteObject("org.freedesktop.DBus", "/org/freedesktop/DBus", DBus::class.java, false)
            try {
                while (!daemon.NameHasOwner(MPRIS_BUS_NAME)) delay(25)
                val props = bus.getRemoteObject(MPRIS_BUS_NAME, MPRIS_PATH, Properties::class.java, false)
                val root = bus.getRemoteObject(MPRIS_BUS_NAME, MPRIS_PATH, MprisRoot::class.java, false)
                val controls = bus.getRemoteObject(MPRIS_BUS_NAME, MPRIS_PATH, MprisPlayer::class.java, false)
                val introspect = bus.getRemoteObject(MPRIS_BUS_NAME, MPRIS_PATH, Introspectable::class.java, false)
                val xml = introspect.Introspect()
                assertTrue(xml.contains("""<property name="Metadata" type="a{sv}" access="read""""))
                assertTrue(xml.contains("""<arg type="o" direction="in"/>"""))
                assertTrue(xml.contains("""<signal name="Seeked">"""))

                val properties = props.GetAll(MPRIS_PLAYER)
                assertEquals("Paused", properties.getValue("PlaybackStatus").value)
                assertEquals(1_000_000L, properties.getValue("Position").value)
                assertEquals("Listen", props.Get<String>(MPRIS_ROOT, "Identity"))
                val first = metadata(props)
                assertEquals("Bus fixture", first.getValue("xesam:title"))
                assertEquals(120_000_000L, first.getValue("mpris:length"))
                val firstTrack = first.getValue("mpris:trackid") as DBusPath

                val changed = Channel<Map<String, Variant<*>>>(Channel.UNLIMITED)
                val seeks = Channel<Long>(Channel.UNLIMITED)
                val sender = daemon.GetNameOwner(MPRIS_BUS_NAME)
                bus.addSigHandler(Properties.PropertiesChanged::class.java, sender) { signal ->
                    if (signal.interfaceName == MPRIS_PLAYER) changed.trySend(signal.propertiesChanged)
                }.use {
                    bus.addSigHandler(MprisPlayer.Seeked::class.java, sender) { seeks.trySend(it.position) }.use {
                        props.Set(MPRIS_PLAYER, "Volume", 0.25)
                        var update = changed.receive()
                        while ("Volume" !in update) update = changed.receive()
                        assertEquals(0.25, update.getValue("Volume").value)
                        assertFalse("Position" in update)
                        assertEquals(0.25, props.Get<Double>(MPRIS_PLAYER, "Volume"), 0.0)

                        controls.Seek(500_000L)
                        controls.Seek(500_000L)
                        assertEquals(1_500_000L, seeks.receive())
                        assertEquals(2_000_000L, seeks.receive())
                        assertEquals(2_000_000L, props.Get<Long>(MPRIS_PLAYER, "Position"))
                        controls.Next()
                        player.state.first { it.currentIndex == 1 }
                        val secondTrack = metadata(props).getValue("mpris:trackid") as DBusPath
                        assertFalse(firstTrack.path == secondTrack.path)
                        controls.SetPosition(firstTrack, 9_000_000L)
                        controls.SetPosition(secondTrack, 2_500_000L)
                        assertEquals(2_500_000L, seeks.receive())
                        assertEquals(2_500_000L, props.Get<Long>(MPRIS_PLAYER, "Position"))

                        props.Set(MPRIS_PLAYER, "LoopStatus", "Playlist")
                        props.Set(MPRIS_PLAYER, "Rate", 1.25)
                        props.Set(MPRIS_PLAYER, "Shuffle", true)
                        player.state.first { it.repeat == RepeatMode.ALL && it.speed == 1.25f && it.shuffle }
                        controls.Stop()
                        player.state.first { it.positionMs == 0L }
                        assertEquals("Stopped", props.Get<String>(MPRIS_PLAYER, "PlaybackStatus"))
                    }
                }

                root.Raise()
                val valid = "https://youtu.be/$id"
                controls.OpenUri("https://private.example/redirect?to=$valid")
                controls.OpenUri(valid)
                root.Quit()
                assertEquals("raise", calls.receive())
                assertEquals(valid, calls.receive())
                assertEquals("quit", calls.receive())
            } finally {
                session.cancelAndJoin()
            }
            assertFalse(daemon.NameHasOwner(MPRIS_BUS_NAME))
        }
    }

    // The dbus-java Properties.Get client unwraps variants recursively, unlike GetAll.
    private fun metadata(props: Properties) = props.Get<Map<String, Any>>(MPRIS_PLAYER, "Metadata")
}
