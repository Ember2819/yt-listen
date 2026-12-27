package dev.ytlisten.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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
    }
}
