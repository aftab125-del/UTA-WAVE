package com.uta.wave.data.local

import android.database.sqlite.SQLiteDatabase

/** Minimal schema execution and inspection contract allowing pure-JVM migration tests. */
internal interface SchemaExecutor {
    fun execSQL(sql: String)
    fun hasColumn(table: String, column: String): Boolean
}

/** Single sequential schema step from [fromVersion] to [toVersion]. */
internal data class DatabaseMigration(
    val fromVersion: Int,
    val toVersion: Int,
    val description: String,
    val migrate: (SchemaExecutor) -> Unit
)

/** SQLite adapter executing schema statements and `PRAGMA table_info` lookups. */
internal class AndroidSqliteSchemaExecutor(
    private val db: SQLiteDatabase
) : SchemaExecutor {
    override fun execSQL(sql: String) {
        db.execSQL(sql)
    }

    override fun hasColumn(table: String, column: String): Boolean {
        LocalDatabaseMigrations.requireValidIdentifier(table, "table")
        LocalDatabaseMigrations.requireValidIdentifier(column, "column")
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIdx >= 0 && cursor.getString(nameIdx).equals(column, ignoreCase = true)) {
                    return true
                }
            }
        }
        return false
    }
}

/**
 * Versioned SQLite migration registry for [LocalDatabase].
 *
 * New features increment [CURRENT_VERSION] and append a sequential `DatabaseMigration(n, n + 1)`
 * step without dropping or overwriting existing user data.
 */
internal object LocalDatabaseMigrations {
    const val CURRENT_VERSION = 6

    private val identifierRegex = Regex("^[a-zA-Z_][a-zA-Z0-9_]*$")

    private val baselineStatements: List<String> = listOf(
        """
        CREATE TABLE IF NOT EXISTS tracks (
            id TEXT PRIMARY KEY NOT NULL,
            video_id TEXT NOT NULL,
            title TEXT NOT NULL,
            artist TEXT NOT NULL,
            album TEXT,
            artwork_url TEXT NOT NULL,
            duration_seconds INTEGER NOT NULL DEFAULT 0,
            is_synced_lyrics INTEGER NOT NULL DEFAULT 0,
            cached_at INTEGER NOT NULL
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_tracks_video_id ON tracks (video_id)",
        """
        CREATE TABLE IF NOT EXISTS playlists (
            id TEXT PRIMARY KEY NOT NULL,
            name TEXT NOT NULL,
            description TEXT,
            created_at INTEGER NOT NULL,
            updated_at INTEGER NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS playlist_tracks (
            playlist_id TEXT NOT NULL,
            track_id TEXT NOT NULL,
            position INTEGER NOT NULL DEFAULT 0,
            added_at INTEGER NOT NULL,
            PRIMARY KEY (playlist_id, track_id),
            FOREIGN KEY (playlist_id) REFERENCES playlists (id) ON DELETE CASCADE,
            FOREIGN KEY (track_id) REFERENCES tracks (id) ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_playlist_tracks_pos ON playlist_tracks (playlist_id, position)",
        """
        CREATE TABLE IF NOT EXISTS favorites (
            track_id TEXT PRIMARY KEY NOT NULL,
            liked_at INTEGER NOT NULL,
            FOREIGN KEY (track_id) REFERENCES tracks (id) ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_favorites_liked_at ON favorites (liked_at DESC)",
        """
        CREATE TABLE IF NOT EXISTS history (
            track_id TEXT PRIMARY KEY NOT NULL,
            last_played_at INTEGER NOT NULL,
            play_count INTEGER NOT NULL DEFAULT 1,
            FOREIGN KEY (track_id) REFERENCES tracks (id) ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_history_last_played ON history (last_played_at DESC)",
        """
        CREATE TABLE IF NOT EXISTS listening_logs (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            track_id TEXT NOT NULL,
            timestamp INTEGER NOT NULL,
            duration_seconds INTEGER NOT NULL DEFAULT 180,
            FOREIGN KEY (track_id) REFERENCES tracks (id) ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_listening_logs_time ON listening_logs (timestamp DESC)",
        """
        CREATE TABLE IF NOT EXISTS recognized (
            track_id TEXT PRIMARY KEY NOT NULL,
            recognized_at INTEGER NOT NULL,
            FOREIGN KEY (track_id) REFERENCES tracks (id) ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_recognized_time ON recognized (recognized_at DESC)",
        """
        CREATE TABLE IF NOT EXISTS downloads (
            track_id TEXT PRIMARY KEY NOT NULL,
            file_path TEXT NOT NULL,
            downloaded_at INTEGER NOT NULL,
            file_size_bytes INTEGER NOT NULL DEFAULT 0,
            quality TEXT NOT NULL DEFAULT 'LOSSLESS',
            FOREIGN KEY (track_id) REFERENCES tracks (id) ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_downloads_time ON downloads (downloaded_at DESC)",
        """
        CREATE TABLE IF NOT EXISTS hidden_songs (
            track_id TEXT PRIMARY KEY NOT NULL,
            hidden_at INTEGER NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS speed_dial (
            track_id TEXT PRIMARY KEY NOT NULL,
            pinned_at INTEGER NOT NULL,
            FOREIGN KEY (track_id) REFERENCES tracks (id) ON DELETE CASCADE
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_speed_dial_time ON speed_dial (pinned_at DESC)",
        """
        CREATE TABLE IF NOT EXISTS playlist_deleted_tracks (
            playlist_id TEXT NOT NULL,
            track_id TEXT NOT NULL,
            video_id TEXT NOT NULL,
            deleted_at INTEGER NOT NULL,
            PRIMARY KEY (playlist_id, track_id)
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_playlist_deleted_tracks ON playlist_deleted_tracks (playlist_id, video_id)",
        """
        CREATE TABLE IF NOT EXISTS deleted_playlists (
            playlist_id TEXT PRIMARY KEY NOT NULL,
            deleted_at INTEGER NOT NULL
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS idx_deleted_playlists ON deleted_playlists (playlist_id)",
        """
        CREATE TABLE IF NOT EXISTS lyrics_translations (
            cache_key TEXT PRIMARY KEY NOT NULL,
            translated_lines_json TEXT NOT NULL,
            target_language TEXT NOT NULL,
            updated_at INTEGER NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS song_custom_edits (
            track_id TEXT PRIMARY KEY NOT NULL,
            video_id TEXT,
            custom_lrc TEXT,
            lyrics_offset_ms INTEGER NOT NULL DEFAULT 0,
            custom_title TEXT,
            custom_artist TEXT,
            custom_album TEXT,
            custom_artwork_uri TEXT,
            updated_at INTEGER NOT NULL DEFAULT 0
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS beat_analysis (
            track_id TEXT PRIMARY KEY NOT NULL,
            bpm REAL NOT NULL,
            first_beat_offset_ms INTEGER NOT NULL,
            confidence REAL NOT NULL,
            mix_in_point_ms INTEGER,
            mix_out_point_ms INTEGER,
            key_pitch_class INTEGER,
            key_is_minor INTEGER,
            analyzed_at INTEGER NOT NULL DEFAULT 0
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS podcast_progress (
            episode_id TEXT PRIMARY KEY NOT NULL,
            video_id TEXT NOT NULL,
            title TEXT NOT NULL,
            show_name TEXT,
            show_browse_id TEXT,
            artwork_url TEXT,
            position_ms INTEGER NOT NULL DEFAULT 0,
            duration_ms INTEGER NOT NULL DEFAULT 0,
            finished INTEGER NOT NULL DEFAULT 0,
            dismissed INTEGER NOT NULL DEFAULT 0,
            updated_at INTEGER NOT NULL
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS followed_podcasts (
            show_id TEXT PRIMARY KEY NOT NULL,
            title TEXT NOT NULL,
            author TEXT,
            artwork_url TEXT,
            followed_at INTEGER NOT NULL
        )
        """.trimIndent()
    )

    val migrations: List<DatabaseMigration> = listOf(
        DatabaseMigration(
            fromVersion = 1,
            toVersion = 2,
            description = "Consolidate baseline tables (recognized, downloads, tombstones) and ensure downloads.quality column"
        ) { exec ->
            createBaselineSchema(exec)
            addColumnIfMissing(
                exec = exec,
                table = "downloads",
                column = "quality",
                definition = "TEXT NOT NULL DEFAULT 'LOSSLESS'"
            )
        },
        DatabaseMigration(
            fromVersion = 2,
            toVersion = 3,
            description = "Add SQLite table for persistent bilingual lyrics translation cache"
        ) { exec ->
            exec.execSQL(
                """
                CREATE TABLE IF NOT EXISTS lyrics_translations (
                    cache_key TEXT PRIMARY KEY NOT NULL,
                    translated_lines_json TEXT NOT NULL,
                    target_language TEXT NOT NULL,
                    updated_at INTEGER NOT NULL
                )
                """.trimIndent()
            )
        },
        DatabaseMigration(
            fromVersion = 3,
            toVersion = 4,
            description = "Add song_custom_edits table for custom LRC, lyrics offset, and track metadata overrides"
        ) { exec ->
            exec.execSQL(
                """
                CREATE TABLE IF NOT EXISTS song_custom_edits (
                    track_id TEXT PRIMARY KEY NOT NULL,
                    video_id TEXT,
                    custom_lrc TEXT,
                    lyrics_offset_ms INTEGER NOT NULL DEFAULT 0,
                    custom_title TEXT,
                    custom_artist TEXT,
                    custom_album TEXT,
                    custom_artwork_uri TEXT,
                    updated_at INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent()
            )
        },
        DatabaseMigration(
            fromVersion = 4,
            toVersion = 5,
            description = "Add beat_analysis table for offline BPM, beat phase, mix points, and musical key"
        ) { exec ->
            exec.execSQL(
                """
                CREATE TABLE IF NOT EXISTS beat_analysis (
                    track_id TEXT PRIMARY KEY NOT NULL,
                    bpm REAL NOT NULL,
                    first_beat_offset_ms INTEGER NOT NULL,
                    confidence REAL NOT NULL,
                    mix_in_point_ms INTEGER,
                    mix_out_point_ms INTEGER,
                    key_pitch_class INTEGER,
                    key_is_minor INTEGER,
                    analyzed_at INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent()
            )
        },
        DatabaseMigration(
            fromVersion = 5,
            toVersion = 6,
            description = "Add podcast_progress and followed_podcasts tables for episode resume and show subscriptions"
        ) { exec ->
            exec.execSQL(
                """
                CREATE TABLE IF NOT EXISTS podcast_progress (
                    episode_id TEXT PRIMARY KEY NOT NULL,
                    video_id TEXT NOT NULL,
                    title TEXT NOT NULL,
                    show_name TEXT,
                    show_browse_id TEXT,
                    artwork_url TEXT,
                    position_ms INTEGER NOT NULL DEFAULT 0,
                    duration_ms INTEGER NOT NULL DEFAULT 0,
                    finished INTEGER NOT NULL DEFAULT 0,
                    dismissed INTEGER NOT NULL DEFAULT 0,
                    updated_at INTEGER NOT NULL
                )
                """.trimIndent()
            )
            exec.execSQL(
                """
                CREATE TABLE IF NOT EXISTS followed_podcasts (
                    show_id TEXT PRIMARY KEY NOT NULL,
                    title TEXT NOT NULL,
                    author TEXT,
                    artwork_url TEXT,
                    followed_at INTEGER NOT NULL
                )
                """.trimIndent()
            )
        }
    )

    fun createBaselineSchema(exec: SchemaExecutor) {
        baselineStatements.forEach(exec::execSQL)
    }

    fun ensureBaselineIntegrity(exec: SchemaExecutor) {
        createBaselineSchema(exec)
        addColumnIfMissing(
            exec = exec,
            table = "downloads",
            column = "quality",
            definition = "TEXT NOT NULL DEFAULT 'LOSSLESS'"
        )
    }

    fun addColumnIfMissing(
        exec: SchemaExecutor,
        table: String,
        column: String,
        definition: String
    ) {
        requireValidIdentifier(table, "table")
        requireValidIdentifier(column, "column")
        if (!exec.hasColumn(table, column)) {
            exec.execSQL("ALTER TABLE $table ADD COLUMN $column $definition")
        }
    }

    fun runMigrations(
        exec: SchemaExecutor,
        oldVersion: Int,
        newVersion: Int,
        registry: List<DatabaseMigration> = migrations
    ): List<DatabaseMigration> {
        if (oldVersion >= newVersion) return emptyList()

        val applied = mutableListOf<DatabaseMigration>()
        var current = oldVersion
        while (current < newVersion) {
            val step = registry.firstOrNull { it.fromVersion == current && it.toVersion == current + 1 }
                ?: error("Missing LocalDatabase migration step from $current to ${current + 1}")
            step.migrate(exec)
            applied.add(step)
            current = step.toVersion
        }
        return applied
    }

    fun requireValidIdentifier(value: String, label: String) {
        require(identifierRegex.matches(value)) { "Invalid SQL $label identifier: '$value'" }
    }
}
