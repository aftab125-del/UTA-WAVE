package com.uta.wave.core.metadata

object CleanerRules {
    val JUNK_PATTERNS = listOf(
        Regex(
            """\s*\(.*?\b(official\s+music\s+video|official\s+video|official\s+audio|music\s+video|lyric\s+video|lyrics\s+video|official\s+visualizer|visualizer|video|audio|mv|pv|hd|hq|4k|1080p|720p|60fps|uhd)\b.*?\)""",
            RegexOption.IGNORE_CASE
        ),
        Regex(
            """\s*\[.*?\b(official\s+music\s+video|official\s+video|official\s+audio|music\s+video|lyric\s+video|lyrics\s+video|official\s+visualizer|visualizer|video|audio|mv|pv|hd|hq|4k|1080p|720p|60fps|uhd)\b.*?\]""",
            RegexOption.IGNORE_CASE
        ),
        Regex("""\s*【.*?\b(official|mv|pv|video|audio|lyrics)\b.*?】""", RegexOption.IGNORE_CASE),
        Regex("""\s*「.*?\b(official|mv|pv|video|audio|lyrics)\b.*?」""", RegexOption.IGNORE_CASE),
        Regex("""\s*\|.*$"""),
        Regex("""\s*//.*$"""),
        Regex("""\s*#\w+"""),
        Regex("""\s*-\s*(official|video|audio|lyrics|lyric|visualizer).*$""", RegexOption.IGNORE_CASE)
    )

    val VERSION_PATTERNS = listOf(
        Regex("""\b(remix|flip|bootleg|vip|re-edit|club mix|dub)\b""", RegexOption.IGNORE_CASE) to VersionType.REMIX,
        Regex("""\b(live|session|unplugged|in concert|live at [a-zA-Z0-9\s]+)\b""", RegexOption.IGNORE_CASE) to VersionType.LIVE,
        Regex("""\b(acoustic|orchestral|symphonic)\b""", RegexOption.IGNORE_CASE) to VersionType.ACOUSTIC,
        Regex("""\b(remaster|remastered|deluxe|anniversary)\b""", RegexOption.IGNORE_CASE) to VersionType.REMASTER,
        Regex("""\b(instrumental|karaoke)\b""", RegexOption.IGNORE_CASE) to VersionType.INSTRUMENTAL,
        Regex("""\b(cover)\b""", RegexOption.IGNORE_CASE) to VersionType.COVER,
        Regex("""\b(radio edit)\b""", RegexOption.IGNORE_CASE) to VersionType.RADIO_EDIT,
        Regex("""\b(extended|extended mix)\b""", RegexOption.IGNORE_CASE) to VersionType.EXTENDED,
        Regex("""\b(slowed|slowed \+ reverb|reverb)\b""", RegexOption.IGNORE_CASE) to VersionType.SLOWED,
        Regex("""\b(sped up|nightcore)\b""", RegexOption.IGNORE_CASE) to VersionType.SPED_UP,
        Regex("""\b(edit|version)\b""", RegexOption.IGNORE_CASE) to VersionType.EDIT
    )

    val ARTIST_SEPARATORS = listOf(
        " & ",
        ", ",
        " feat. ",
        " feat ",
        " ft. ",
        " ft ",
        " featuring ",
        " and ",
        " x ",
        " X "
    )
}
