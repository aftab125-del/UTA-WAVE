package com.uta.wave.data.modules

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class SpineSource(
    val name: String = "",
    val lang: String = "all",
    val id: String = "",
    val baseUrl: String = "."
)

data class SpineModule(
    val id: String,
    val name: String,
    val author: String = "",
    val version: String = "",
    val code: Int = 0,
    val type: String = "MODULE",
    val description: String = "",
    val tags: List<String> = emptyList(),
    val size: Long = 0L,
    val sizeLabel: String = "",
    val download: String = "",
    val logo: String? = null,
    val icon: String? = null,
    val lastUpdated: String = "",
    val trusted: Boolean = false,
    val featured: Boolean = false,
    val nsfw: Boolean = false,
    val sources: List<SpineSource> = emptyList()
) {
    val isLossless: Boolean
        get() = tags.any {
            val upper = it.uppercase(Locale.ROOT)
            upper.contains("LOSSLESS") || upper.contains("HI-RES") || upper.contains("FLAC")
        }

    val hasHiRes: Boolean
        get() = tags.any { it.uppercase(Locale.ROOT).contains("HI-RES") }

    val isDolbyAtmos: Boolean
        get() = tags.any {
            val upper = it.uppercase(Locale.ROOT)
            upper.contains("ATMOS") || upper.contains("DOLBY")
        }
}

data class InstalledJsModule(
    val module: SpineModule,
    val baseUrl: String = "",
    val enabled: Boolean = true,
    val priority: Int = 0
)

data class ModuleSearchResult(
    val id: String = "",
    val title: String = "",
    val artist: String = "",
    val artistId: String? = null,
    val album: String = "",
    val albumId: String? = null,
    val albumCover: String? = null,
    val duration: Int = 0,
    val trackNumber: Int = 0,
    val audioQuality: String = "",
    val format: String = ""
)

data class ModuleSearchResponse(
    val tracks: List<ModuleSearchResult> = emptyList(),
    val total: Int = 0
)

data class ModuleStreamTrack(
    val id: String = "",
    val audioQuality: String = "",
    val mimeType: String? = null,
    val bitDepth: Int? = null,
    val sampleRate: Double? = null,
    val bitrate: Int? = null
)

data class ModuleStreamResponse(
    val streamUrl: String? = null,
    val track: ModuleStreamTrack? = null
)

data class ModuleResolvedStream(
    val url: String,
    val moduleName: String,
    val qualityLabel: String
)

/**
 * Pure JSON index parser and response serializers for QuickJS community modules.
 */
object ModuleIndex {
    private val EXCLUDED_CATEGORIES = setOf("category:artworks", "category:testing")

    fun parseModules(body: String): List<SpineModule> {
        if (body.isBlank()) return emptyList()
        return runCatching {
            val trimmed = body.trim()
            if (trimmed.startsWith("[")) {
                return@runCatching parseModuleArray(JSONArray(trimmed)).distinctBy { it.id }
            }
            val obj = JSONObject(trimmed)
            val result = mutableListOf<SpineModule>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (!key.startsWith("category:") || key in EXCLUDED_CATEGORIES) continue
                val arr = obj.optJSONArray(key) ?: continue
                result.addAll(parseModuleArray(arr))
            }
            if (result.isEmpty() && obj.has("modules")) {
                obj.optJSONArray("modules")?.let { result.addAll(parseModuleArray(it)) }
            }
            result.distinctBy { it.id }
        }.getOrDefault(emptyList())
    }

    private fun parseModuleArray(arr: JSONArray): List<SpineModule> = buildList {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id", "").trim()
            val name = obj.optString("name", "").trim()
            if (id.isBlank() || name.isBlank()) continue
            val tags = parseStringList(obj.optJSONArray("tags")).ifEmpty {
                parseStringList(obj.optJSONArray("labels"))
            }
            val sourcesArr = obj.optJSONArray("sources") ?: JSONArray()
            val sources = buildList {
                for (j in 0 until sourcesArr.length()) {
                    val s = sourcesArr.optJSONObject(j) ?: continue
                    add(
                        SpineSource(
                            name = s.optString("name", ""),
                            lang = s.optString("lang", "all"),
                            id = s.optString("id", ""),
                            baseUrl = s.optString("baseUrl", ".")
                        )
                    )
                }
            }
            add(
                SpineModule(
                    id = id,
                    name = name,
                    author = obj.optString("author", ""),
                    version = obj.optString("version", ""),
                    code = obj.optInt("code", 0),
                    type = obj.optString("type", "MODULE"),
                    description = obj.optString("description", ""),
                    tags = tags,
                    size = obj.optLong("size", 0L),
                    sizeLabel = obj.optString("sizeLabel", ""),
                    download = obj.optString("download", ""),
                    logo = obj.optString("logo", "").ifBlank { null },
                    icon = obj.optString("icon", "").ifBlank { null },
                    lastUpdated = obj.optString("lastUpdated", ""),
                    trusted = obj.optBoolean("trusted", false),
                    featured = obj.optBoolean("featured", false),
                    nsfw = obj.optBoolean("nsfw", false),
                    sources = sources
                )
            )
        }
    }

    private fun parseStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                arr.optString(i, "").trim().takeIf { it.isNotBlank() }?.let { add(it) }
            }
        }
    }

    internal fun parseSearchResponse(rawJson: String): ModuleSearchResponse {
        val obj = JSONObject(rawJson)
        val err = obj.optString("error", "")
        if (err.isNotBlank()) throw IllegalStateException(err)
        val tracksArr = obj.optJSONArray("tracks") ?: JSONArray()
        val tracks = buildList {
            for (i in 0 until tracksArr.length()) {
                val t = tracksArr.optJSONObject(i) ?: continue
                val id = t.optString("id", "").trim()
                if (id.isBlank()) continue
                add(
                    ModuleSearchResult(
                        id = id,
                        title = t.optString("title", ""),
                        artist = t.optString("artist", ""),
                        artistId = t.optString("artistId", "").ifBlank { null },
                        album = t.optString("album", ""),
                        albumId = t.optString("albumId", "").ifBlank { null },
                        albumCover = t.optString("albumCover", "").ifBlank { null },
                        duration = t.optInt("duration", 0),
                        trackNumber = t.optInt("trackNumber", 0),
                        audioQuality = t.optString("audioQuality", ""),
                        format = t.optString("format", "")
                    )
                )
            }
        }
        return ModuleSearchResponse(
            tracks = tracks,
            total = obj.optInt("total", tracks.size)
        )
    }

    internal fun parseStreamResponse(rawJson: String): ModuleStreamResponse {
        val obj = JSONObject(rawJson)
        val err = obj.optString("error", "")
        if (err.isNotBlank()) throw IllegalStateException(err)
        val streamUrl = obj.optString("streamUrl", "").trim().takeIf { it.isNotBlank() }
        val trackObj = obj.optJSONObject("track")
        val track = if (trackObj != null) {
            ModuleStreamTrack(
                id = trackObj.optString("id", ""),
                audioQuality = trackObj.optString("audioQuality", ""),
                mimeType = trackObj.optString("mimeType", "").ifBlank { null },
                bitDepth = if (trackObj.has("bitDepth") && !trackObj.isNull("bitDepth")) trackObj.optInt("bitDepth") else null,
                sampleRate = if (trackObj.has("sampleRate") && !trackObj.isNull("sampleRate")) trackObj.optDouble("sampleRate") else null,
                bitrate = if (trackObj.has("bitrate") && !trackObj.isNull("bitrate")) trackObj.optInt("bitrate") else null
            )
        } else {
            null
        }
        return ModuleStreamResponse(streamUrl = streamUrl, track = track)
    }

    internal fun encodeInstalledModules(list: List<InstalledJsModule>): String {
        val arr = JSONArray()
        list.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("id", item.module.id)
                    put("name", item.module.name)
                    put("author", item.module.author)
                    put("version", item.module.version)
                    put("description", item.module.description)
                    put("download", item.module.download)
                    put("tags", JSONArray(item.module.tags))
                    put("baseUrl", item.baseUrl)
                    put("enabled", item.enabled)
                    put("priority", item.priority)
                }
            )
        }
        return arr.toString()
    }

    internal fun decodeInstalledModules(jsonStr: String): List<InstalledJsModule> {
        if (jsonStr.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(jsonStr)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").trim()
                    val name = obj.optString("name", "").trim()
                    if (id.isBlank() || name.isBlank()) continue
                    val tags = parseStringList(obj.optJSONArray("tags"))
                    add(
                        InstalledJsModule(
                            module = SpineModule(
                                id = id,
                                name = name,
                                author = obj.optString("author", ""),
                                version = obj.optString("version", ""),
                                description = obj.optString("description", ""),
                                tags = tags,
                                download = obj.optString("download", "")
                            ),
                            baseUrl = obj.optString("baseUrl", ""),
                            enabled = obj.optBoolean("enabled", true),
                            priority = obj.optInt("priority", i)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
