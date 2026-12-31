package dev.ytlisten.tray

import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import javax.imageio.ImageIO
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.Struct
import org.freedesktop.dbus.TypeRef
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.annotations.DBusProperties
import org.freedesktop.dbus.annotations.DBusProperty
import org.freedesktop.dbus.annotations.DBusProperty.Access.READ
import org.freedesktop.dbus.annotations.Position
import org.freedesktop.dbus.annotations.PropertiesEmitsChangedSignal.EmitChangeSignal.CONST
import org.freedesktop.dbus.errors.PropertyReadOnly
import org.freedesktop.dbus.errors.UnknownInterface
import org.freedesktop.dbus.errors.UnknownProperty
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.types.Variant

internal const val TRAY_ITEM = "org.kde.StatusNotifierItem"
internal const val TRAY_ITEM_PATH = "/StatusNotifierItem"
private const val ICON_SIZE = 64

@DBusInterfaceName(TRAY_ITEM)
@DBusProperties(value = [
    DBusProperty(name = "Category", type = String::class, access = READ, emitChangeSignal = CONST),
    DBusProperty(name = "Id", type = String::class, access = READ, emitChangeSignal = CONST),
    DBusProperty(name = "Title", type = String::class, access = READ, emitChangeSignal = CONST),
    DBusProperty(name = "Status", type = String::class, access = READ, emitChangeSignal = CONST),
    DBusProperty(name = "WindowId", type = Int::class, access = READ, emitChangeSignal = CONST),
    DBusProperty(name = "IconName", type = String::class, access = READ, emitChangeSignal = CONST),
    DBusProperty(name = "IconPixmap", type = TrayPixmapList::class, access = READ, emitChangeSignal = CONST),
    DBusProperty(name = "ToolTip", type = TrayToolTip::class, access = READ, emitChangeSignal = CONST),
    DBusProperty(name = "Menu", type = DBusPath::class, access = READ, emitChangeSignal = CONST),
    DBusProperty(name = "ItemIsMenu", type = Boolean::class, access = READ, emitChangeSignal = CONST),
])
internal interface StatusNotifierItem : DBusInterface {
    fun Activate(x: Int, y: Int)
    fun ContextMenu(x: Int, y: Int)
    fun SecondaryActivate(x: Int, y: Int)
    fun Scroll(delta: Int, orientation: String)
}

internal interface TrayPixmapList : TypeRef<List<TrayPixmap>>

internal class TrayPixmap(
    @field:Position(0) val width: Int,
    @field:Position(1) val height: Int,
    @field:Position(2) val argb: ByteArray,
) : Struct()

@JvmSuppressWildcards
internal class TrayToolTip(
    @field:Position(0) val iconName: String,
    @field:Position(1) val pixmaps: List<TrayPixmap>,
    @field:Position(2) val title: String,
    @field:Position(3) val description: String,
) : Struct()

internal class ListenStatusNotifier(
    private val onShow: () -> Unit,
    private val onPlayPause: () -> Unit,
) : TrayProperties(TRAY_ITEM, statusNotifierProperties()), StatusNotifierItem {
    override fun getObjectPath() = TRAY_ITEM_PATH
    override fun Activate(x: Int, y: Int) = onShow()
    override fun ContextMenu(x: Int, y: Int) = onShow()
    override fun SecondaryActivate(x: Int, y: Int) = onPlayPause()
    override fun Scroll(delta: Int, orientation: String) = Unit
}

private fun statusNotifierProperties(): Map<String, Variant<*>> {
    val source = ListenStatusNotifier::class.java.getResourceAsStream("/listen/icon.png")?.use { ImageIO.read(it) }
        ?: throw java.io.IOException("Missing Listen tray icon")
    val scaled = BufferedImage(ICON_SIZE, ICON_SIZE, BufferedImage.TYPE_INT_ARGB)
    val graphics = scaled.createGraphics()
    try {
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        graphics.drawImage(source, 0, 0, ICON_SIZE, ICON_SIZE, null)
    } finally {
        graphics.dispose()
    }
    return mapOf(
        "Category" to Variant("ApplicationStatus"),
        "Id" to Variant("listen"),
        "Title" to Variant("Listen"),
        "Status" to Variant("Active"),
        "WindowId" to Variant(0),
        "IconName" to Variant(""),
        "IconPixmap" to Variant(listOf(scaled.toTrayPixmap()), "a(iiay)"),
        "ToolTip" to Variant(TrayToolTip("", emptyList(), "Listen", ""), "(sa(iiay)ss)"),
        "Menu" to Variant(DBusPath(TRAY_MENU_PATH)),
        "ItemIsMenu" to Variant(false),
    )
}

internal fun BufferedImage.toTrayPixmap(): TrayPixmap {
    val bytes = ByteBuffer.allocate(width * height * Int.SIZE_BYTES)
    bytes.asIntBuffer().put(getRGB(0, 0, width, height, null, 0, width))
    return TrayPixmap(width, height, bytes.array())
}

internal abstract class TrayProperties(
    private val name: String,
    private val properties: Map<String, Variant<*>>,
) : Properties {
    override fun GetAll(interfaceName: String): Map<String, Variant<*>> {
        if (interfaceName != name) throw UnknownInterface("Unknown tray interface")
        return properties
    }

    @Suppress("UNCHECKED_CAST")
    override fun <A> Get(interfaceName: String, propertyName: String): A =
        (GetAll(interfaceName)[propertyName] ?: throw UnknownProperty("Unknown tray property")) as A

    override fun <A> Set(interfaceName: String, propertyName: String, value: A) {
        if (propertyName !in GetAll(interfaceName)) throw UnknownProperty("Unknown tray property")
        throw PropertyReadOnly("Read-only tray property")
    }
}
