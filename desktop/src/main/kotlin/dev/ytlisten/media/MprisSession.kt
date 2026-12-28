package dev.ytlisten.media

import dev.ytlisten.core.RepeatMode
import dev.ytlisten.playback.DesktopPlayer
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.connections.IDisconnectCallback
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.errors.InvalidMethodArgument
import org.freedesktop.dbus.errors.PropertyReadOnly
import org.freedesktop.dbus.errors.UnknownInterface
import org.freedesktop.dbus.errors.UnknownProperty
import org.freedesktop.dbus.exceptions.DBusException
import org.freedesktop.dbus.exceptions.DBusExecutionException
import org.freedesktop.dbus.exceptions.InvalidBusAddressException
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.types.Variant

internal suspend fun serveMediaControls(
    player: DesktopPlayer,
    onRaise: () -> Unit,
    onQuit: () -> Unit,
    onLink: (String) -> Unit,
) = withContext(Dispatchers.IO) {
    if (!System.getProperty("os.name").equals("Linux", ignoreCase = true)) return@withContext
    val disconnected = CompletableDeferred<Unit>()
    try {
        val connection = DBusConnectionBuilder.forSessionBus()
            .withShared(false)
            .withDisconnectCallback(object : IDisconnectCallback {
                override fun disconnectOnError(error: IOException) {
                    disconnected.complete(Unit)
                }
            })
            .receivingThreadConfig()
            .withMethodCallThreadCount(1)
            .connectionConfig()
        connection.transportConfig().withTimeout(500).withRegisterSelf(false)
        connection.build().use { bus ->
            bus.register()
            val endpoint = MprisSession(player, onRaise, onQuit, onLink)
            var previous = endpoint.playerProperties()
            bus.exportObject(MPRIS_PATH, endpoint)
            try {
                coroutineScope {
                    val properties = launch {
                        combine(
                            player.state.distinctUntilChanged { old, new -> old.hasSameMprisProperties(new) },
                            player.volumeChanges,
                            player.mediaStopped,
                        ) { state, volume, stopped ->
                            state.mprisProperties(volume, stopped)
                        }.collect { current ->
                            val changed = current.filter { (name, value) -> previous[name] != value }
                            if (changed.isNotEmpty()) {
                                bus.sendMessage(Properties.PropertiesChanged(MPRIS_PATH, MPRIS_PLAYER, changed, emptyList()))
                            }
                            previous = current
                        }
                    }
                    val seeks = launch(start = CoroutineStart.UNDISPATCHED) {
                        player.seekEvents.collect { position ->
                            bus.sendMessage(MprisPlayer.Seeked(MPRIS_PATH, position.mprisMicros()))
                        }
                    }
                    bus.requestBusName(MPRIS_BUS_NAME)
                    disconnected.await()
                    properties.cancel()
                    seeks.cancel()
                }
            } finally {
                bus.unExportObject(MPRIS_PATH)
            }
        }
    } catch (_: InvalidBusAddressException) {
        // Empty or invalid session address.
    } catch (_: DBusException) {
        // A desktop session bus is optional.
    } catch (_: DBusExecutionException) {
        // A bus can disappear while the application is running.
    } catch (_: IOException) {
        // Closing a disconnected Unix socket can fail.
    }
}

private val rootProperties = mapOf(
    "Identity" to Variant("Listen"),
    "DesktopEntry" to Variant("dev.ytlisten.Listen"),
    "CanRaise" to Variant(true),
    "CanQuit" to Variant(true),
    "HasTrackList" to Variant(false),
    "SupportedUriSchemes" to Variant(mprisUriSchemes, "as"),
    "SupportedMimeTypes" to Variant(emptyList<String>(), "as"),
)

private class MprisSession(
    private val player: DesktopPlayer,
    private val onRaise: () -> Unit,
    private val onQuit: () -> Unit,
    private val onLink: (String) -> Unit,
) : MprisRoot, MprisPlayer, Properties {
    override fun getObjectPath() = MPRIS_PATH
    override fun Raise() = onRaise()
    override fun Quit() = onQuit()
    override fun Next() = player.next()
    override fun Previous() = player.previous()
    override fun Pause() = player.setPlaying(false)
    override fun PlayPause() = player.playPause()
    override fun Stop() = player.stopPlayback()
    override fun Play() = player.setPlaying(true)

    override fun Seek(offset: Long) {
        if (offset == 0L) return
        val occurrence = player.state.value.occurrence ?: return
        player.seekByOccurrence(occurrence, offset)
    }

    override fun SetPosition(trackId: DBusPath, position: Long) {
        val state = player.state.value
        val occurrence = state.occurrence ?: return
        if (trackId.path != trackPath(occurrence) || position < 0) return
        if (state.durationMs > 0 && position > state.durationMs.mprisMicros()) return
        player.seekToOccurrence(occurrence, position / 1_000)
    }

    override fun OpenUri(uri: String) {
        mprisOpenLink(uri)?.let(onLink)
    }

    fun playerProperties() = player.state.value.mprisProperties(player.volume, player.mediaStopped.value)

    override fun GetAll(interfaceName: String): Map<String, Variant<*>> = when (interfaceName) {
        MPRIS_ROOT -> rootProperties
        MPRIS_PLAYER -> player.state.value.let { state ->
            state.mprisProperties(player.volume, player.mediaStopped.value) +
                ("Position" to Variant(state.positionMs.mprisMicros()))
        }
        else -> throw UnknownInterface("Unknown MPRIS interface")
    }

    @Suppress("UNCHECKED_CAST")
    override fun <A> Get(interfaceName: String, propertyName: String): A {
        val value = if (interfaceName == MPRIS_PLAYER && propertyName == "Position") position()
        else GetAll(interfaceName)[propertyName] ?: throw UnknownProperty("Unknown MPRIS property")
        return value as A
    }

    override fun <A> Set(interfaceName: String, propertyName: String, value: A) {
        if (interfaceName == MPRIS_PLAYER) {
            when (propertyName) {
                "LoopStatus" -> return player.setRepeat(when (value) {
                    "None" -> RepeatMode.OFF
                    "Track" -> RepeatMode.ONE
                    "Playlist" -> RepeatMode.ALL
                    else -> throw InvalidMethodArgument("Invalid LoopStatus")
                })
                "Rate" -> {
                    val rate = finiteDouble(value)
                    if (rate == 0.0) Pause()
                    else player.setSpeed(rate.coerceIn(MIN_RATE, MAX_RATE).toFloat())
                    return
                }
                "Shuffle" -> return player.setShuffle(value as? Boolean ?: throw InvalidMethodArgument("Expected a boolean"))
                "Volume" -> {
                    player.volume = finiteDouble(value).coerceIn(0.0, 1.0).toFloat()
                    return
                }
            }
        }
        if (propertyName in GetAll(interfaceName)) throw PropertyReadOnly("Read-only MPRIS property")
        throw UnknownProperty("Unknown MPRIS property")
    }

    private fun position() = Variant(player.state.value.positionMs.mprisMicros())

    private fun finiteDouble(value: Any?) =
        (value as? Double)?.takeIf(Double::isFinite) ?: throw InvalidMethodArgument("Expected a finite double")
}
