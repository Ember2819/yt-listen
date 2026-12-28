package dev.ytlisten.media

import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.TypeRef
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.annotations.DBusProperties
import org.freedesktop.dbus.annotations.DBusProperty
import org.freedesktop.dbus.annotations.DBusProperty.Access.READ
import org.freedesktop.dbus.annotations.PropertiesEmitsChangedSignal.EmitChangeSignal.CONST
import org.freedesktop.dbus.annotations.PropertiesEmitsChangedSignal.EmitChangeSignal.FALSE
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.messages.DBusSignal
import org.freedesktop.dbus.types.Variant

internal const val MPRIS_ROOT = "org.mpris.MediaPlayer2"
internal const val MPRIS_PLAYER = "$MPRIS_ROOT.Player"
internal const val MPRIS_BUS_NAME = "$MPRIS_ROOT.Listen"
internal const val MPRIS_PATH = "/org/mpris/MediaPlayer2"

@DBusInterfaceName(MPRIS_ROOT)
@DBusProperties(value = [
    DBusProperty(name = "CanQuit", type = Boolean::class, access = READ, emitChangeSignal = CONST),
    DBusProperty(name = "CanRaise", type = Boolean::class, access = READ, emitChangeSignal = CONST),
    DBusProperty(name = "HasTrackList", type = Boolean::class, access = READ, emitChangeSignal = CONST),
    DBusProperty(name = "Identity", type = String::class, access = READ, emitChangeSignal = CONST),
    DBusProperty(name = "DesktopEntry", type = String::class, access = READ, emitChangeSignal = CONST),
    DBusProperty(name = "SupportedUriSchemes", type = MprisStringList::class, access = READ, emitChangeSignal = CONST),
    DBusProperty(name = "SupportedMimeTypes", type = MprisStringList::class, access = READ, emitChangeSignal = CONST),
])
internal interface MprisRoot : DBusInterface {
    fun Raise()
    fun Quit()
}

@DBusInterfaceName(MPRIS_PLAYER)
@DBusProperties(value = [
    DBusProperty(name = "PlaybackStatus", type = String::class, access = READ),
    DBusProperty(name = "LoopStatus", type = String::class),
    DBusProperty(name = "Rate", type = Double::class),
    DBusProperty(name = "Shuffle", type = Boolean::class),
    DBusProperty(name = "Metadata", type = MprisMetadata::class, access = READ),
    DBusProperty(name = "Volume", type = Double::class),
    DBusProperty(name = "Position", type = Long::class, access = READ, emitChangeSignal = FALSE),
    DBusProperty(name = "MinimumRate", type = Double::class, access = READ, emitChangeSignal = CONST),
    DBusProperty(name = "MaximumRate", type = Double::class, access = READ, emitChangeSignal = CONST),
    DBusProperty(name = "CanGoNext", type = Boolean::class, access = READ),
    DBusProperty(name = "CanGoPrevious", type = Boolean::class, access = READ),
    DBusProperty(name = "CanPlay", type = Boolean::class, access = READ),
    DBusProperty(name = "CanPause", type = Boolean::class, access = READ),
    DBusProperty(name = "CanSeek", type = Boolean::class, access = READ),
    DBusProperty(name = "CanControl", type = Boolean::class, access = READ, emitChangeSignal = CONST),
])
internal interface MprisPlayer : DBusInterface {
    fun Next()
    fun Previous()
    fun Pause()
    fun PlayPause()
    fun Stop()
    fun Play()
    fun Seek(offset: Long)
    fun SetPosition(trackId: DBusPath, position: Long)
    fun OpenUri(uri: String)

    class Seeked(path: String, val position: Long) : DBusSignal(path, position)
}

internal interface MprisStringList : TypeRef<List<String>>
internal interface MprisMetadata : TypeRef<Map<String, Variant<*>>>
