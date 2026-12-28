package dev.ytlisten.data

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteStatement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/**
 * Guards the "updates never wipe the library" rule without an emulator: every schema version has an
 * exported schema file, every step has a migration, and shipped schemas never change.
 */
class MigrationsTest {
    private val schemaDir = File("schemas/dev.ytlisten.data.AppDatabase")

    private fun schema(version: Int) = Json.parseToJsonElement(File(schemaDir, "$version.json").readText())
        .jsonObject.getValue("database").jsonObject

    @Test fun everyVersionHasAnExportedSchema() {
        for (v in 1..DB_VERSION) {
            val f = File(schemaDir, "$v.json")
            assertTrue("Missing ${f.path}: build once so Room exports it, then commit it", f.isFile)
            assertEquals(v, schema(v).getValue("version").jsonPrimitive.int)
        }
    }

    @Test fun everyStepHasAMigration() {
        val manual = MIGRATIONS.map { it.startVersion to it.endVersion }
        for (v in 1 until DB_VERSION) {
            val step = v to v + 1
            assertTrue("No migration $v -> ${v + 1}; add one to MIGRATIONS or AUTO_MIGRATIONS", step in manual || step in AUTO_MIGRATIONS)
        }
    }

    @Test fun populatedV3AssignsPr14PlaylistIdentitiesInCreationAndRowOrder() {
        val rows = listOf(8L to 10L, 12L to 10L, 3L to 20L)
        val recorded = linkedMapOf<Long, String>()
        val sql = mutableListOf<String>()
        var index = -1
        var id = 0L
        var identity = ""
        val cursor = proxy<Cursor> { name, args ->
            when (name) {
                "moveToNext" -> ++index < rows.size
                "getLong" -> if (args.single() == 0) rows[index].first else rows[index].second
                "close" -> null
                else -> error(name)
            }
        }
        val statement = proxy<SupportSQLiteStatement> { name, args ->
            when (name) {
                "bindLong" -> {
                    id = args[1] as Long
                    null
                }
                "bindString" -> {
                    identity = args[1] as String
                    null
                }
                "executeUpdateDelete" -> {
                    recorded[id] = identity
                    1
                }
                "close" -> null
                else -> error(name)
            }
        }
        val db = proxy<SupportSQLiteDatabase> { name, args ->
            sql += args.single() as String
            when (name) {
                "execSQL" -> null
                "query" -> cursor
                "compileStatement" -> statement
                else -> error(name)
            }
        }

        Migration3To4.migrate(db)

        assertTrue(sql[0].startsWith("ALTER TABLE playlists ADD COLUMN syncId"))
        assertTrue(sql[1].endsWith("ORDER BY createdAt, id"))
        assertEquals("UPDATE playlists SET syncId = ? WHERE id = ?", sql[2])
        assertEquals("301fb614-a746-3159-936e-e6e46cd20f50", recorded[8])
        assertEquals(legacyListId(10, 1), recorded[12])
        assertEquals(legacyListId(20, 0), recorded[3])
        assertEquals(3, recorded.values.toSet().size)
        assertTrue(sql.any { "TABLE IF NOT EXISTS sync_marks" in it })
        assertTrue(sql.any { "TABLE IF NOT EXISTS contributions" in it })
    }

    private inline fun <reified T> proxy(crossinline call: (String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            call(method.name, args ?: emptyArray())
        } as T

    /** Changing an entity without bumping DB_VERSION rewrites the shipped schema and would break existing installs. */
    @Test fun shippedBaselineIsUnchanged() {
        assertEquals(
            "Version 1 schema changed: bump DB_VERSION and add a migration instead of editing shipped entities",
            "4e6f1c93787195bc6257aaa606641505",
            schema(1).getValue("identityHash").jsonPrimitive.content,
        )
        assertEquals(
            "The version 2 schema was shipped before server account links",
            "a79c6fde893a5e0218d8445753f648b5",
            schema(2).getValue("identityHash").jsonPrimitive.content,
        )
        assertEquals(
            "Listen 1.11.0 uses schema 3. Bump DB_VERSION and add a migration for later changes.",
            "0fc3493c2728fa61894d5059e5df6cb1",
            schema(3).getValue("identityHash").jsonPrimitive.content,
        )
        assertEquals(
            "Version 4 added device sync without replacing the Navidrome schema",
            "007bfa7ee1c1b3e6ac5c02c024f261cb",
            schema(4).getValue("identityHash").jsonPrimitive.content,
        )
    }
}
