package dev.ytlisten.tray

import dev.ytlisten.core.RepeatMode
import dev.ytlisten.data.Engine
import dev.ytlisten.data.PlaybackSnapshot
import dev.ytlisten.data.QueuedStream
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.errors.PropertyReadOnly
import org.freedesktop.dbus.errors.UnknownInterface
import org.freedesktop.dbus.errors.UnknownProperty
import org.freedesktop.dbus.interfaces.DBus
import org.freedesktop.dbus.interfaces.Introspectable
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StatusNotifierSessionTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun registersWithHostAndRecoversOnPrivateBus() = runBlocking {
        // dbus-run-session -- env LISTEN_TEST_MPRIS=1 ./gradlew :desktop:test --tests '*StatusNotifierSessionTest'
        assumeTrue(System.getenv("LISTEN_TEST_MPRIS") == "1" && !System.getenv("DBUS_SESSION_BUS_ADDRESS").isNullOrBlank())
        val engine = Engine(folder.newFolder())
        try {
            withTimeout(15_000) { verifySession(engine) }
        } finally {
            engine.shutdown()
        }
    }

    private suspend fun verifySession(engine: Engine) = coroutineScope {
        val id = "videoTray01"
        engine.playbackState.save(PlaybackSnapshot(
            queueIds = listOf(id, id),
            index = 0,
            positionMs = 1_000,
            shuffle = false,
            repeat = RepeatMode.OFF,
            speed = 1f,
            streams = mapOf(id to QueuedStream("Private track title", "Private artist", 120)),
        ))
        val player = engine.player
        player.state.first { it.current != null }
        val availability = Channel<Boolean>(Channel.UNLIMITED)
        val actions = Channel<String>(Channel.UNLIMITED)

        openBus().use { host ->
            val daemon = host.getRemoteObject("org.freedesktop.DBus", "/org/freedesktop/DBus", DBus::class.java, false)
            assertFalse(daemon.NameHasOwner(WATCHER_NAME))
            val session = launch {
                serveStatusNotifier(
                    player,
                    onShow = { actions.trySend("show") },
                    onQuit = { actions.trySend("quit") },
                    onSync = { actions.trySend("sync") },
                    onHelp = { actions.trySend("help") },
                    onAvailability = { availability.trySend(it) },
                )
            }
            val itemName = openBus().use { watcherBus ->
                val watcher = FakeWatcher(watcherBus)
                val service = watcher.registrations.receive()
                assertNull(withTimeoutOrNull(150) { availability.receive() })

                watcher.setHost(true)
                assertTrue(availability.receive())
                val item = host.getRemoteObject(service, TRAY_ITEM_PATH, StatusNotifierItem::class.java, false)
                val properties = host.getRemoteObject(service, TRAY_ITEM_PATH, Properties::class.java, false)
                val itemProperties = properties.GetAll(TRAY_ITEM)
                assertEquals("Listen", itemProperties.getValue("Title").value)
                assertEquals("Listen", properties.Get<String>(TRAY_ITEM, "Title"))
                assertEquals("Active", itemProperties.getValue("Status").value)
                assertFalse(itemProperties.toString().contains("Private"))
                val pixmap = itemProperties.getValue("IconPixmap")
                assertEquals("a(iiay)", pixmap.sig)
                val pixels = ((pixmap.value as List<*>).single() as Array<*>)
                assertEquals(64, pixels[0])
                assertEquals(64, pixels[1])
                assertEquals(64 * 64 * 4, (pixels[2] as List<*>).size)

                item.Activate(0, 0)
                assertEquals("show", actions.receive())
                val menuPath = (itemProperties.getValue("Menu").value as DBusPath).path
                val introspect = host.getRemoteObject(service, menuPath, Introspectable::class.java, false)
                assertTrue(introspect.Introspect().contains("""type="(ia{sv}av)" direction="out""""))
                val menu = host.getRemoteObject(service, menuPath, TrayMenu::class.java, false)
                val layout = menu.GetLayout(0, -1, emptyList()).second
                assertEquals(7, layout.children.size)
                val labels = menu.GetGroupProperties(emptyList(), listOf("label")).associate {
                    it.properties["label"]?.value to it.id
                }
                fun click(label: String) = menu.Event(labels.getValue(label), "clicked", Variant(0), UInt32(0))
                click("Next")
                player.state.first { it.currentIndex == 1 }
                click("Previous")
                player.state.first { it.currentIndex == 0 }
                for ((label, action) in listOf(
                    "Show Listen" to "show",
                    "Device sync" to "sync",
                    "Keyboard shortcuts" to "help",
                    "Quit Listen" to "quit",
                )) {
                    click(label)
                    assertEquals(action, actions.receive())
                }

                watcher.setHost(false)
                assertFalse(availability.receive())
                watcher.setHost(true, propertyOnly = true)
                assertTrue(availability.receive())
                service
            }
            assertFalse(availability.receive())

            openBus().use { watcherBus ->
                val watcher = FakeWatcher(watcherBus, hasHost = true)
                assertEquals(itemName, watcher.registrations.receive())
                assertTrue(availability.receive())
                session.cancelAndJoin()
                assertFalse(availability.receive())
                assertFalse(daemon.NameHasOwner(itemName))
            }
        }
    }

    private fun openBus() = DBusConnectionBuilder.forSessionBus().withShared(false).build()
}

internal class FakeWatcher(private val bus: DBusConnection, hasHost: Boolean = false) : StatusNotifierWatcher, Properties {
    val registrations = Channel<String>(Channel.UNLIMITED)
    @Volatile private var hostRegistered = hasHost
    @Volatile private var item = ""

    init {
        bus.exportObject(WATCHER_PATH, this)
        bus.requestBusName(WATCHER_NAME)
    }

    override fun getObjectPath() = WATCHER_PATH

    override fun RegisterStatusNotifierItem(service: String) {
        item = service + TRAY_ITEM_PATH
        registrations.trySend(service)
    }

    fun setHost(registered: Boolean, propertyOnly: Boolean = false) {
        hostRegistered = registered
        val signal = when {
            propertyOnly -> Properties.PropertiesChanged(WATCHER_PATH, WATCHER_NAME,
                mapOf(WATCHER_HAS_HOST to Variant(registered)), emptyList())
            registered -> StatusNotifierWatcher.StatusNotifierHostRegistered(WATCHER_PATH)
            else -> StatusNotifierWatcher.StatusNotifierHostUnregistered(WATCHER_PATH)
        }
        bus.sendMessage(signal)
    }

    override fun GetAll(interfaceName: String): Map<String, Variant<*>> {
        if (interfaceName != WATCHER_NAME) throw UnknownInterface(interfaceName)
        return mapOf(
            WATCHER_HAS_HOST to Variant(hostRegistered),
            WATCHER_ITEMS to Variant(listOf(item).filter { it.isNotEmpty() }, "as"),
        )
    }

    @Suppress("UNCHECKED_CAST")
    override fun <A> Get(interfaceName: String, propertyName: String): A =
        (GetAll(interfaceName)[propertyName] ?: throw UnknownProperty(propertyName)) as A

    override fun <A> Set(interfaceName: String, propertyName: String, value: A) {
        throw PropertyReadOnly(propertyName)
    }
}
