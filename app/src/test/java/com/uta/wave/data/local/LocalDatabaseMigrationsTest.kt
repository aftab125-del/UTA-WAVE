package com.uta.wave.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalDatabaseMigrationsTest {

    private class FakeSchemaExecutor(
        initialColumns: Map<String, Set<String>> = emptyMap()
    ) : SchemaExecutor {
        val executedSql = mutableListOf<String>()
        private val columns = initialColumns
            .mapValues { it.value.toMutableSet() }
            .toMutableMap()

        override fun execSQL(sql: String) {
            executedSql += sql
            val match = Regex("""ALTER TABLE\s+(\w+)\s+ADD COLUMN\s+(\w+)""", RegexOption.IGNORE_CASE)
                .find(sql)
            if (match != null) {
                val table = match.groupValues[1]
                val column = match.groupValues[2]
                columns.getOrPut(table) { mutableSetOf() }.add(column)
            }
        }

        override fun hasColumn(table: String, column: String): Boolean {
            return columns[table]?.any { it.equals(column, ignoreCase = true) } == true
        }
    }

    @Test
    fun baselineSchemaCreatesAllTablesIdempotentlyWithoutDestructiveStatements() {
        val exec = FakeSchemaExecutor()
        LocalDatabaseMigrations.createBaselineSchema(exec)

        val expectedTables = listOf(
            "tracks",
            "playlists",
            "playlist_tracks",
            "favorites",
            "history",
            "listening_logs",
            "recognized",
            "downloads",
            "hidden_songs",
            "speed_dial",
            "playlist_deleted_tracks",
            "deleted_playlists",
            "lyrics_translations",
            "song_custom_edits",
            "beat_analysis",
            "podcast_progress",
            "followed_podcasts"
        )

        expectedTables.forEach { table ->
            assertTrue(
                "Missing CREATE TABLE IF NOT EXISTS for $table",
                exec.executedSql.any { it.contains("CREATE TABLE IF NOT EXISTS $table", ignoreCase = true) }
            )
        }
        assertFalse(
            "Baseline DDL must never drop tables",
            exec.executedSql.any { it.contains("DROP TABLE", ignoreCase = true) }
        )
    }

    @Test
    fun upgradeFromV1ToCurrentAddsMissingQualityColumn() {
        val exec = FakeSchemaExecutor(mapOf("downloads" to setOf("track_id", "file_path")))

        val applied = LocalDatabaseMigrations.runMigrations(
            exec = exec,
            oldVersion = 1,
            newVersion = LocalDatabaseMigrations.CURRENT_VERSION
        )

        assertEquals(5, applied.size)
        assertEquals(1, applied[0].fromVersion)
        assertEquals(2, applied[0].toVersion)
        assertEquals(2, applied[1].fromVersion)
        assertEquals(3, applied[1].toVersion)
        assertEquals(3, applied[2].fromVersion)
        assertEquals(4, applied[2].toVersion)
        assertEquals(4, applied[3].fromVersion)
        assertEquals(5, applied[3].toVersion)
        assertEquals(5, applied[4].fromVersion)
        assertEquals(6, applied[4].toVersion)
        assertTrue(exec.hasColumn("downloads", "quality"))
        assertTrue(
            exec.executedSql.any { it.contains("CREATE TABLE IF NOT EXISTS lyrics_translations", ignoreCase = true) }
        )
        assertTrue(
            exec.executedSql.any { it.contains("CREATE TABLE IF NOT EXISTS song_custom_edits", ignoreCase = true) }
        )
        assertTrue(
            exec.executedSql.any { it.contains("CREATE TABLE IF NOT EXISTS beat_analysis", ignoreCase = true) }
        )
        assertTrue(
            exec.executedSql.any { it.contains("CREATE TABLE IF NOT EXISTS podcast_progress", ignoreCase = true) }
        )
        assertTrue(
            exec.executedSql.any { it.contains("CREATE TABLE IF NOT EXISTS followed_podcasts", ignoreCase = true) }
        )
        assertTrue(
            exec.executedSql.any { it.startsWith("ALTER TABLE downloads ADD COLUMN quality") }
        )
    }

    @Test
    fun upgradeSkipsAlterWhenQualityColumnAlreadyExists() {
        val exec = FakeSchemaExecutor(mapOf("downloads" to setOf("track_id", "quality")))

        LocalDatabaseMigrations.runMigrations(
            exec = exec,
            oldVersion = 1,
            newVersion = LocalDatabaseMigrations.CURRENT_VERSION
        )

        assertFalse(
            exec.executedSql.any { it.startsWith("ALTER TABLE downloads ADD COLUMN quality") }
        )
    }

    @Test
    fun runMigrationsNoOpsWhenAlreadyAtTargetVersion() {
        val exec = FakeSchemaExecutor()
        val applied = LocalDatabaseMigrations.runMigrations(
            exec = exec,
            oldVersion = 2,
            newVersion = 2
        )
        assertTrue(applied.isEmpty())
        assertTrue(exec.executedSql.isEmpty())
    }

    @Test(expected = IllegalStateException::class)
    fun runMigrationsFailsFastOnMissingStep() {
        val exec = FakeSchemaExecutor()
        LocalDatabaseMigrations.runMigrations(
            exec = exec,
            oldVersion = 1,
            newVersion = 99,
            registry = LocalDatabaseMigrations.migrations
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun addColumnIfMissingRejectsUnsafeIdentifiers() {
        val exec = FakeSchemaExecutor()
        LocalDatabaseMigrations.addColumnIfMissing(
            exec = exec,
            table = "tracks; DROP TABLE tracks",
            column = "foo",
            definition = "TEXT"
        )
    }
}
