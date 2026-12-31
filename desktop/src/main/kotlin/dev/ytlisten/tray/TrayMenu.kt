package dev.ytlisten.tray

import org.freedesktop.dbus.Struct
import org.freedesktop.dbus.Tuple
import org.freedesktop.dbus.TypeRef
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.annotations.DBusProperties
import org.freedesktop.dbus.annotations.DBusProperty
import org.freedesktop.dbus.annotations.DBusProperty.Access.READ
import org.freedesktop.dbus.annotations.MethodNoReply
import org.freedesktop.dbus.annotations.Position
import org.freedesktop.dbus.annotations.PropertiesEmitsChangedSignal.EmitChangeSignal.CONST
import org.freedesktop.dbus.errors.InvalidMethodArgument
import org.freedesktop.dbus.errors.UnknownProperty
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant

internal const val TRAY_MENU = "com.canonical.dbusmenu"
internal const val TRAY_MENU_PATH = "/MenuBar"

@DBusInterfaceName(TRAY_MENU)
@DBusProperties(value = [
    DBusProperty(name = "Version", type = UInt32::class, access = READ, emitChangeSignal = CONST),
    DBusProperty(name = "TextDirection", type = String::class, access = READ, emitChangeSignal = CONST),
    DBusProperty(name = "Status", type = String::class, access = READ, emitChangeSignal = CONST),
    DBusProperty(name = "IconThemePath", type = TrayStringList::class, access = READ, emitChangeSignal = CONST),
])
@JvmSuppressWildcards
internal interface TrayMenu : DBusInterface {
    fun GetLayout(parentId: Int, recursionDepth: Int, propertyNames: List<String>): MenuResult<UInt32, MenuLayout>
    fun GetGroupProperties(ids: List<Int>, propertyNames: List<String>): List<MenuProperties>
    fun GetProperty(id: Int, name: String): Variant<*>

    @MethodNoReply
    fun Event(id: Int, eventId: String, data: Variant<*>, timestamp: UInt32)
    fun EventGroup(events: List<MenuEvent>): List<Int>
    fun AboutToShow(id: Int): Boolean
    fun AboutToShowGroup(ids: List<Int>): MenuResult<List<Int>, List<Int>>
}

internal interface TrayStringList : TypeRef<List<String>>

internal class MenuResult<A, B>(
    @field:Position(0) val first: A,
    @field:Position(1) val second: B,
) : Tuple()

@JvmSuppressWildcards
internal class MenuLayout(
    @field:Position(0) val id: Int,
    @field:Position(1) val properties: Map<String, Variant<*>>,
    @field:Position(2) val children: List<Variant<*>>,
) : Struct()

@JvmSuppressWildcards
internal class MenuProperties(
    @field:Position(0) val id: Int,
    @field:Position(1) val properties: Map<String, Variant<*>>,
) : Struct()

internal class MenuEvent(
    @field:Position(0) val id: Int,
    @field:Position(1) val eventId: String,
    @field:Position(2) val data: Variant<*>,
    @field:Position(3) val timestamp: UInt32,
) : Struct()

private val menuProperties = mapOf(
    "Version" to Variant(UInt32(4)),
    "TextDirection" to Variant("ltr"),
    "Status" to Variant("normal"),
    "IconThemePath" to Variant(emptyList<String>(), "as"),
)

internal class ListenTrayMenu(
    private val entries: List<Pair<String, () -> Unit>>,
) : TrayProperties(TRAY_MENU, menuProperties), TrayMenu {
    private val items = listOf(mapOf("children-display" to Variant("submenu"))) +
        entries.map { (label, _) -> mapOf("label" to Variant(label)) }

    override fun getObjectPath() = TRAY_MENU_PATH

    override fun GetLayout(parentId: Int, recursionDepth: Int, propertyNames: List<String>): MenuResult<UInt32, MenuLayout> {
        val children = if (parentId == 0 && recursionDepth != 0) {
            entries.indices.map { index ->
                val id = index + 1
                Variant(MenuLayout(id, itemProperties(id, propertyNames), emptyList()), "(ia{sv}av)")
            }
        } else {
            emptyList()
        }
        return MenuResult(UInt32(1), MenuLayout(parentId, itemProperties(parentId, propertyNames), children))
    }

    override fun GetGroupProperties(ids: List<Int>, propertyNames: List<String>): List<MenuProperties> {
        val requested = ids.ifEmpty { items.indices.toList() }
        return requested.filter { it in items.indices }.map { MenuProperties(it, itemProperties(it, propertyNames)) }
    }

    override fun GetProperty(id: Int, name: String): Variant<*> {
        val properties = itemProperties(id, emptyList())
        return properties[name] ?: when (name) {
            "enabled", "visible" -> Variant(true)
            "type" -> Variant("standard")
            else -> throw UnknownProperty("Unknown menu item property")
        }
    }

    override fun Event(id: Int, eventId: String, data: Variant<*>, timestamp: UInt32) {
        if (eventId == "clicked") entries.getOrNull(id - 1)?.second?.invoke()
    }

    override fun EventGroup(events: List<MenuEvent>): List<Int> {
        events.forEach { Event(it.id, it.eventId, it.data, it.timestamp) }
        return events.map { it.id }.filterNot { it in items.indices }
    }

    override fun AboutToShow(id: Int): Boolean {
        if (id !in items.indices) throw InvalidMethodArgument("Unknown menu item")
        return false
    }

    override fun AboutToShowGroup(ids: List<Int>): MenuResult<List<Int>, List<Int>> =
        MenuResult(emptyList(), ids.filterNot { it in items.indices })

    private fun itemProperties(id: Int, names: List<String>): Map<String, Variant<*>> {
        val properties = items.getOrNull(id) ?: throw InvalidMethodArgument("Unknown menu item")
        return if (names.isEmpty()) properties else properties.filterKeys { it in names }
    }
}
