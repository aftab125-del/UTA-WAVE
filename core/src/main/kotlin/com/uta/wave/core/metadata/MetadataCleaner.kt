package com.uta.wave.core.metadata

object MetadataCleaner {

    fun clean(rawTitle: String, rawArtist: String = ""): CleanedMetadata {
        val junkTags = mutableListOf<String>()
        val featuredArtists = mutableListOf<String>()

        var currentTitle = sanitizeUnicode(rawTitle)
        var currentArtist = sanitizeUnicode(rawArtist)

        val split = splitArtistTitle(currentTitle, currentArtist)
        currentTitle = split.title
        if (split.artist.isNotBlank()) {
            currentArtist = split.artist
        }

        val extraction = extractTagsAndVersions(currentTitle)
        currentTitle = extraction.cleanedTitle
        junkTags.addAll(extraction.junkTags)
        featuredArtists.addAll(extraction.featuredArtists)

        currentArtist = scrubChannelJunk(currentArtist)
        val (primaryArtist, splitExtras) = splitArtists(currentArtist)
        featuredArtists.addAll(splitExtras)

        currentTitle = normalizeTitle(currentTitle)

        return CleanedMetadata(
            rawTitle = rawTitle,
            rawArtist = rawArtist,
            cleanTitle = currentTitle,
            primaryArtist = primaryArtist,
            cleanArtist = currentArtist.ifBlank { primaryArtist },
            featuredArtists = featuredArtists.distinct().filter {
                it.isNotBlank() && !it.equals(primaryArtist, ignoreCase = true)
            },
            version = extraction.version,
            junkTags = junkTags.distinct()
        )
    }

    private fun sanitizeUnicode(input: String): String {
        return input
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace(Regex("[‘’´`]"), "'")
            .replace(Regex("[“”]"), "\"")
            .replace(Regex("[\\p{So}\\p{Cn}]"), "")
            .trim()
    }

    private data class TitleArtistSplit(val title: String, val artist: String)

    private fun splitArtistTitle(title: String, artist: String): TitleArtistSplit {
        val parts = title.split(Regex("""\s+-\s+"""))
        if (parts.size >= 2) {
            val potentialArtist = parts[0].trim()
            val potentialTitle = parts.drop(1).joinToString(" - ").trim()
            if (potentialTitle.isNotBlank()) {
                val isRightSideVersionOrJunk =
                    potentialTitle.startsWith("(") ||
                        potentialTitle.startsWith("[") ||
                        potentialTitle.startsWith("【") ||
                        potentialTitle.startsWith("「") ||
                        extractTagsAndVersions(potentialTitle).cleanedTitle.isBlank() ||
                        CleanerRules.VERSION_PATTERNS.any { it.first.matches(potentialTitle) } ||
                        CleanerRules.JUNK_PATTERNS.any { it.matches(potentialTitle) } ||
                        potentialTitle.matches(
                            Regex("""(?i)\b(official\s+video|official\s+music\s+video|official\s+audio|music\s+video|lyric\s+video|lyrics\s+video|official\s+visualizer|visualizer|video|audio|mv|pv|hd|hq|4k|1080p|720p|60fps|uhd)\b""")
                        )

                if (artist.isNotBlank()) {
                    if (!isRightSideVersionOrJunk &&
                        (potentialArtist.contains(artist, ignoreCase = true) ||
                            artist.contains(potentialArtist, ignoreCase = true) ||
                            artist.contains("Topic", ignoreCase = true) ||
                            artist.contains("VEVO", ignoreCase = true))
                    ) {
                        return TitleArtistSplit(potentialTitle, potentialArtist)
                    }
                } else if (!isRightSideVersionOrJunk) {
                    return TitleArtistSplit(potentialTitle, potentialArtist)
                }
            }
        }
        return TitleArtistSplit(title, artist)
    }

    private data class TagExtractionResult(
        val cleanedTitle: String,
        val junkTags: List<String>,
        val featuredArtists: List<String>,
        val version: VersionInfo?
    )

    private fun extractTagsAndVersions(title: String): TagExtractionResult {
        var workingTitle = title
        val junkTags = mutableListOf<String>()
        val featuredArtists = mutableListOf<String>()
        var version: VersionInfo? = null

        val pipeMatch = Regex("""\s*(?:\||//)\s*(.*)$""").find(workingTitle)
        if (pipeMatch != null) {
            val trailing = pipeMatch.groupValues[1].trim()
            val isJunk = CleanerRules.JUNK_PATTERNS.any { it.containsMatchIn(trailing) } ||
                trailing.contains(
                    Regex("""\b(official|video|visualizer|audio|mv|pv|lyrics?|remaster|hd|4k)\b""", RegexOption.IGNORE_CASE)
                )
            if (isJunk) {
                junkTags.add(trailing)
                workingTitle = workingTitle.substring(0, pipeMatch.range.first).trim()
            }
        }

        Regex("""\s*#\w+""").findAll(workingTitle).forEach { junkTags.add(it.value.trim()) }
        workingTitle = workingTitle.replace(Regex("""\s*#\w+"""), "").trim()

        val bracketRegex = Regex("""(\(([^()]*)\)|\[([^\[\]]*)\]|【([^【】]*)】|「([^「」]*)」)""")
        val matches = bracketRegex.findAll(workingTitle).toList()

        for (match in matches) {
            val fullMatch = match.value
            val content = (match.groups[2]?.value
                ?: match.groups[3]?.value
                ?: match.groups[4]?.value
                ?: match.groups[5]?.value
                ?: "").trim()

            val featMatch = Regex("""^(?:feat\.?|ft\.?|featuring)\s+(.+)$""", RegexOption.IGNORE_CASE).find(content)
            if (featMatch != null) {
                val (first, rest) = splitArtists(featMatch.groupValues[1].trim())
                featuredArtists.add(first)
                featuredArtists.addAll(rest)
                workingTitle = workingTitle.replaceFirst(fullMatch, " ")
                continue
            }

            var matchedVersion: VersionInfo? = null
            for ((pattern, versionType) in CleanerRules.VERSION_PATTERNS) {
                if (pattern.containsMatchIn(content)) {
                    matchedVersion = VersionInfo(versionType, content)
                    break
                }
            }
            if (matchedVersion != null) {
                if (version == null) version = matchedVersion
                workingTitle = workingTitle.replaceFirst(fullMatch, " ")
                continue
            }

            val isJunk = CleanerRules.JUNK_PATTERNS.any {
                it.containsMatchIn(fullMatch) || it.containsMatchIn(content)
            } || content.matches(
                Regex("""(?i)\b(official|video|audio|mv|pv|lyrics?|visualizer|hd|hq|4k|1080p|720p)\b.*""")
            )
            if (isJunk) {
                junkTags.add(content.ifBlank { fullMatch })
                workingTitle = workingTitle.replaceFirst(fullMatch, " ")
            }
        }

        val inlineFeatRegex = Regex("""(?:\s+|^)(?:feat\.?|ft\.?|featuring)\s+([^()\[\]\-|]+)""", RegexOption.IGNORE_CASE)
        val inlineFeatMatch = inlineFeatRegex.find(workingTitle)
        if (inlineFeatMatch != null) {
            val (first, rest) = splitArtists(inlineFeatMatch.groupValues[1].trim())
            featuredArtists.add(first)
            featuredArtists.addAll(rest)
            workingTitle = workingTitle.removeRange(inlineFeatMatch.range).trim()
        }

        return TagExtractionResult(
            cleanedTitle = workingTitle.trim(),
            junkTags = junkTags,
            featuredArtists = featuredArtists,
            version = version
        )
    }

    private fun scrubChannelJunk(artist: String): String {
        var cleaned = artist.trim()
        if (cleaned.endsWith(" - Topic", ignoreCase = true)) {
            cleaned = cleaned.substring(0, cleaned.length - 8).trim()
        } else if (cleaned.endsWith("- Topic", ignoreCase = true)) {
            cleaned = cleaned.substring(0, cleaned.length - 7).trim()
        }

        if (cleaned.endsWith("VEVO", ignoreCase = true)) {
            val base = cleaned.substring(0, cleaned.length - 4).trim()
            cleaned = splitCamelCase(base)
        }

        if (cleaned.endsWith(" Records", ignoreCase = true)) {
            cleaned = cleaned.dropLast(8).trim()
        } else if (cleaned.endsWith(" Official", ignoreCase = true)) {
            cleaned = cleaned.dropLast(9).trim()
        }
        return cleaned.trim()
    }

    private fun splitCamelCase(text: String): String {
        if (text.contains(" ") || text.all { it.isUpperCase() } || text.all { it.isLowerCase() }) {
            return text
        }
        return text.replace(Regex("(?<=[a-z])(?=[A-Z])"), " ")
    }

    private fun splitArtists(artistString: String): Pair<String, List<String>> {
        if (artistString.isBlank()) return "" to emptyList()
        var currentTokens = listOf(artistString)
        for (sep in CleanerRules.ARTIST_SEPARATORS) {
            val nextTokens = mutableListOf<String>()
            for (token in currentTokens) {
                nextTokens.addAll(token.split(sep))
            }
            currentTokens = nextTokens
        }
        val cleanedArtists = currentTokens.map { it.trim() }.filter { it.isNotBlank() }
        return if (cleanedArtists.isEmpty()) {
            "" to emptyList()
        } else {
            cleanedArtists.first() to cleanedArtists.drop(1)
        }
    }

    private fun normalizeTitle(title: String): String {
        return title.replace(Regex("""\s+"""), " ").trim().trimEnd('-', '–', '—', '|', '/').trim()
    }
}
