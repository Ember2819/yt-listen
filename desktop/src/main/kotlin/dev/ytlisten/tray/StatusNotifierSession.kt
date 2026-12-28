package dev.ytlisten.tray

import dev.ytlisten.playback.DesktopPlayer
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.connections.IDisconnectCallback
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.exceptions.DBusException
import org.freedesktop.dbus.exceptions.DBusExecutionException
import org.freedesktop.dbus.exceptions.InvalidBusAddressException
import org.freedesktop.dbus.interfaces.DBus
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.matchrules.DBusMatchRuleBuilder
import org.freedesktop.dbus.messages.DBusSignal

internal const val WATCHER_NAME = "org.kde.StatusNotifierWatcher"
internal const val WATCHER_PATH = "/StatusNotifierWatcher"
internal const val WATCHER_ITEMS = "RegisteredStatusNotifierItems"
internal const val WATCHER_HAS_HOST = "IsStatusNotifierHostRegistered"
private const val DAEMON_NAME = "org.freedesktop.DBus"
private const val DAEMON_PATH = "/org/freedesktop/DBus"
private val startupRetryMs = longArrayOf(100, 500, 1_500)

@DBusInterfaceName(WATCHER_NAME)
internal interface StatusNotifierWatcher : DBusInterface {
    fun RegisterStatusNotifierItem(service: String)

    class StatusNotifierHostRegistered(path: String) : DBusSignal(path)
    class StatusNotifierHostUnregistered(path: String) : DBusSignal(path)
    class StatusNotifierItemUnregistered(path: String, val item: String) : DBusSignal(path, item)
}

internal suspend fun serveStatusNotifier(
    player: DesktopPlayer,
    onShow: () -> Unit,
    onQuit: () -> Unit,
    onSync: () -> Unit,
    onHelp: () -> Unit,
    onAvailability: (Boolean) -> Unit,
) = withContext(Dispatchers.IO) {
    if (!System.getProperty("os.name").equals("Linux", ignoreCase = true)) return@withContext
    val address = System.getenv("DBUS_SESSION_BUS_ADDRESS")?.takeIf { it.isNotBlank() } ?: return@withContext
    val changes = Channel<Unit>(Channel.CONFLATED)
    try {
        val builder = DBusConnectionBuilder.forAddress(address)
            .withShared(false)
            .withImportWeakReferences(true)
            .withDisconnectCallback(object : IDisconnectCallback {
                override fun disconnectOnError(error: IOException) {
                    changes.close()
                }
            })
            .receivingThreadConfig()
            .withMethodCallThreadCount(1)
            .connectionConfig()
        builder.transportConfig().withTimeout(500).withRegisterSelf(false)
        builder.build().use { bus ->
            runInterruptible { bus.register() }
            bus.exportObject(TRAY_ITEM_PATH, ListenStatusNotifier(onShow, player::playPause))
            bus.exportObject(TRAY_MENU_PATH, ListenTrayMenu(listOf(
                "Show Listen" to onShow,
                "Previous" to player::previous,
                "Play/Pause" to player::playPause,
                "Next" to player::next,
                "Device sync" to onSync,
                "Keyboard shortcuts" to onHelp,
                "Quit Listen" to onQuit,
            )))
            bus.watchTray(changes, onAvailability)
        }
    } catch (_: InvalidBusAddressException) {
        // A session address may be malformed.
    } catch (_: DBusException) {
        // A desktop D-Bus session is optional.
    } catch (_: DBusExecutionException) {
        // The bus can disappear during setup or shutdown.
    } catch (_: IOException) {
        // Closing a disconnected socket can fail.
    } finally {
        changes.close()
    }
}

private suspend fun DBusConnection.watchTray(changes: Channel<Unit>, onAvailability: (Boolean) -> Unit) {
    val daemon = getRemoteObject(DAEMON_NAME, DAEMON_PATH, DBus::class.java, false)
    val itemName = uniqueName
    val itemId = itemName + TRAY_ITEM_PATH
    // All subscriptions belong to this unshared connection and are removed when it closes.
    runInterruptible {
        addSigHandler<DBus.NameOwnerChanged>(DBusMatchRuleBuilder.create()
            .withType(DBus.NameOwnerChanged::class.java)
            .withSender(DAEMON_NAME).withPath(DAEMON_PATH).withArg0123(0, WATCHER_NAME).build()) {
            changes.trySend(Unit)
        }
        addSigHandler<StatusNotifierWatcher.StatusNotifierHostRegistered>(
            watcherSignal(StatusNotifierWatcher.StatusNotifierHostRegistered::class.java).build(),
        ) { changes.trySend(Unit) }
        addSigHandler<StatusNotifierWatcher.StatusNotifierHostUnregistered>(
            watcherSignal(StatusNotifierWatcher.StatusNotifierHostUnregistered::class.java).build(),
        ) { changes.trySend(Unit) }
        addSigHandler<StatusNotifierWatcher.StatusNotifierItemUnregistered>(
            watcherSignal(StatusNotifierWatcher.StatusNotifierItemUnregistered::class.java).build(),
        ) { signal ->
            if (signal.item == itemId || signal.item == itemName) changes.trySend(Unit)
        }
        addSigHandler<Properties.PropertiesChanged>(
            watcherSignal(Properties.PropertiesChanged::class.java).withArg0123(0, WATCHER_NAME).build(),
        ) { signal ->
            if (WATCHER_HAS_HOST in signal.propertiesChanged || WATCHER_HAS_HOST in signal.propertiesRemoved) {
                changes.trySend(Unit)
            }
        }
    }

    var available = false
    fun report(value: Boolean) {
        if (value == available) return
        available = value
        onAvailability(value)
    }

    try {
        var previousOwner: String? = null
        var retry = 0
        while (isConnected) {
            val owner = runInterruptible { daemon.watcherOwner() }
            if (owner != previousOwner) {
                report(false)
                previousOwner = owner
                retry = 0
            }
            val ready = owner?.let {
                runInterruptible { refreshTray(daemon, it, itemName, itemId) }
            }
            report(ready == true)
            // A watcher may acquire its name before exporting the object. Retry that window
            // briefly, then let D-Bus signals drive further refreshes.
            val change = if (owner != null && ready == null && retry < startupRetryMs.size) {
                withTimeoutOrNull(startupRetryMs[retry++]) { changes.receiveCatching() }
            } else {
                changes.receiveCatching()
            }
            if (change != null) {
                if (change.isClosed) break
                retry = 0
            }
        }
    } finally {
        report(false)
    }
}

private fun watcherSignal(type: Class<out DBusSignal>) =
    DBusMatchRuleBuilder.create().withType(type).withPath(WATCHER_PATH)

private fun DBus.watcherOwner(): String? = try {
    GetNameOwner(WATCHER_NAME)
} catch (_: DBusExecutionException) {
    null
}

private fun DBusConnection.refreshTray(daemon: DBus, owner: String, itemName: String, itemId: String): Boolean? {
    // Address the resolved owner so a replacement cannot inherit an earlier registration.
    return try {
        val properties = getRemoteObject(owner, WATCHER_PATH, Properties::class.java, false)
        var values = properties.GetAll(WATCHER_NAME)
        var items = values[WATCHER_ITEMS]?.value as? List<*> ?: return null
        if (itemId !in items && itemName !in items) {
            getRemoteObject(owner, WATCHER_PATH, StatusNotifierWatcher::class.java, false)
                .RegisterStatusNotifierItem(itemName)
            values = properties.GetAll(WATCHER_NAME)
            items = values[WATCHER_ITEMS]?.value as? List<*> ?: return null
        }
        if ((itemId !in items && itemName !in items) || daemon.watcherOwner() != owner) return null
        values[WATCHER_HAS_HOST]?.value as? Boolean
    } catch (_: DBusException) {
        null
    } catch (_: DBusExecutionException) {
        null
    }
}
