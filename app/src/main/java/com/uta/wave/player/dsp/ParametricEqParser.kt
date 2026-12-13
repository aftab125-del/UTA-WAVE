package com.uta.wave.player.dsp

import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Parses and exports Equalizer APO parametric configuration `.txt` files as well as
 * persistent JSON serialization for up to 20 parametric EQ bands + preamp.
 */
object ParametricEqParser {

    private val PREAMP_REGEX =
        Regex("""Preamp:\s*([-+]?\d+(?:\.\d+)?)\s*dB""", RegexOption.IGNORE_CASE)
    private val FC_REGEX =
        Regex("""Fc\s+([-+]?\d+(?:\.\d+)?)\s*(?:Hz)?""", RegexOption.IGNORE_CASE)
    private val GAIN_REGEX =
        Regex("""Gain\s+([-+]?\d+(?:\.\d+)?)\s*(?:dB)?""", RegexOption.IGNORE_CASE)
    private val Q_REGEX =
        Regex("""Q\s+([-+]?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)

    fun parseApoText(content: String, profileName: String = "Imported APO"): ParametricEqProfile {
        var preamp = 0.0
        val bands = mutableListOf<ParametricEqBand>()
        val metadata = mutableMapOf<String, String>()

        for (rawLine in content.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue

            when {
                line.startsWith("Preamp:", ignoreCase = true) -> {
                    val match = PREAMP_REGEX.find(line)
                    val parsed = match?.groupValues?.get(1)?.toDoubleOrNull()
                    if (parsed != null) preamp = parsed.coerceIn(-30.0, 30.0)
                }
                line.startsWith("Filter", ignoreCase = true) -> {
                    parseApoFilterLine(line)?.let { band ->
                        if (bands.size < ParametricEqProfile.MAX_BANDS) {
                            bands += band
                        }
                    }
                }
                else -> {
                    val parts = line.split(":", limit = 2)
                    if (parts.size == 2) {
                        metadata[parts[0].trim()] = parts[1].trim()
                    }
                }
            }
        }

        return ParametricEqProfile(
            id = "apo_${profileName.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_")}",
            name = profileName,
            preamp = preamp,
            bands = bands,
            metadata = metadata
        )
    }

    internal fun parseApoFilterLine(line: String): ParametricEqBand? {
        // Explicit OFF lines are skipped cleanly
        val tokens = line.split(Regex("\\s+"))
        val stateIdx = tokens.indexOfFirst {
            it.equals("ON", ignoreCase = true) || it.equals("OFF", ignoreCase = true)
        }
        if (stateIdx >= 0 && tokens[stateIdx].equals("OFF", ignoreCase = true)) {
            return null
        }

        val type = when {
            tokens.any { it.equals("LSC", ignoreCase = true) || it.equals("LS", ignoreCase = true) } ->
                EqFilterType.LSC
            tokens.any { it.equals("HSC", ignoreCase = true) || it.equals("HS", ignoreCase = true) } ->
                EqFilterType.HSC
            tokens.any { it.equals("LPQ", ignoreCase = true) || it.equals("LP", ignoreCase = true) } ->
                EqFilterType.LPQ
            tokens.any { it.equals("HPQ", ignoreCase = true) || it.equals("HP", ignoreCase = true) } ->
                EqFilterType.HPQ
            tokens.any { it.equals("PK", ignoreCase = true) } ->
                EqFilterType.PK
            else -> return null
        }

        val freq = FC_REGEX.find(line)?.groupValues?.get(1)?.toDoubleOrNull()
            ?.coerceIn(10.0, 24_000.0) ?: return null

        val gain = GAIN_REGEX.find(line)?.groupValues?.get(1)?.toDoubleOrNull()
            ?.coerceIn(-30.0, 30.0)
            ?: if (type == EqFilterType.LPQ || type == EqFilterType.HPQ) 0.0 else return null

        val defaultQ = if (type == EqFilterType.PK) 1.41 else 0.71
        val q = Q_REGEX.find(line)?.groupValues?.get(1)?.toDoubleOrNull()
            ?.coerceIn(0.05, 25.0) ?: defaultQ

        return ParametricEqBand(
            filterType = type,
            frequency = freq,
            gain = gain,
            q = q,
            enabled = true
        )
    }

    fun toApoFormat(profile: ParametricEqProfile): String {
        val sb = StringBuilder()
        sb.appendLine(String.format(Locale.US, "Preamp: %.2f dB", profile.preamp))
        profile.bands.take(ParametricEqProfile.MAX_BANDS).forEachIndexed { idx, band ->
            val state = if (band.enabled) "ON" else "OFF"
            sb.appendLine(
                String.format(
                    Locale.US,
                    "Filter %d: %s %s Fc %.0f Hz Gain %.2f dB Q %.2f",
                    idx + 1,
                    state,
                    band.filterType.shortName,
                    band.frequency,
                    band.gain,
                    band.q
                )
            )
        }
        return sb.toString()
    }

    fun validate(profile: ParametricEqProfile): List<String> {
        val errors = mutableListOf<String>()
        if (profile.preamp !in -30.0..30.0) {
            errors += "Preamp ${profile.preamp} dB is outside -30..+30 dB"
        }
        if (profile.bands.size > ParametricEqProfile.MAX_BANDS) {
            errors += "Profile has ${profile.bands.size} bands (max ${ParametricEqProfile.MAX_BANDS})"
        }
        profile.bands.forEachIndexed { idx, band ->
            if (band.frequency <= 0.0 || band.frequency > 48_000.0) {
                errors += "Band ${idx + 1}: invalid frequency ${band.frequency} Hz"
            }
            if (band.gain !in -30.0..30.0) {
                errors += "Band ${idx + 1}: gain ${band.gain} dB out of range"
            }
            if (band.q <= 0.0 || band.q > 25.0) {
                errors += "Band ${idx + 1}: Q ${band.q} out of range"
            }
        }
        return errors
    }

    fun toJson(profile: ParametricEqProfile): String {
        val bandsArr = JSONArray()
        profile.bands.take(ParametricEqProfile.MAX_BANDS).forEach { band ->
            bandsArr.put(
                JSONObject().apply {
                    put("type", band.filterType.name)
                    put("freq", band.frequency)
                    put("gain", band.gain)
                    put("q", band.q)
                    put("enabled", band.enabled)
                }
            )
        }
        return JSONObject().apply {
            put("id", profile.id)
            put("name", profile.name)
            put("preamp", profile.preamp)
            put("bands", bandsArr)
        }.toString()
    }

    fun fromJson(rawJson: String): ParametricEqProfile? {
        if (rawJson.isBlank()) return null
        return runCatching {
            val obj = JSONObject(rawJson)
            val bandsArr = obj.optJSONArray("bands") ?: JSONArray()
            val bands = buildList {
                val count = minOf(bandsArr.length(), ParametricEqProfile.MAX_BANDS)
                for (i in 0 until count) {
                    val b = bandsArr.optJSONObject(i) ?: continue
                    val type = runCatching {
                        EqFilterType.valueOf(b.optString("type", EqFilterType.PK.name))
                    }.getOrDefault(EqFilterType.PK)
                    add(
                        ParametricEqBand(
                            filterType = type,
                            frequency = b.optDouble("freq", 1000.0).coerceIn(10.0, 24_000.0),
                            gain = b.optDouble("gain", 0.0).coerceIn(-30.0, 30.0),
                            q = b.optDouble("q", 1.41).coerceIn(0.05, 25.0),
                            enabled = b.optBoolean("enabled", true)
                        )
                    )
                }
            }
            ParametricEqProfile(
                id = obj.optString("id", "custom"),
                name = obj.optString("name", "Custom Parametric"),
                preamp = obj.optDouble("preamp", 0.0).coerceIn(-30.0, 30.0),
                bands = bands
            )
        }.getOrNull()
    }

    /** Computes total curve magnitude in dB at [freqHz] for charting & AutoEQ inspection. */
    fun computeCurveDbAt(profile: ParametricEqProfile, freqHz: Double, sampleRate: Int = 48_000): Double {
        var totalDb = profile.preamp
        for (band in profile.bands) {
            if (!band.enabled) continue
            if (band.frequency >= sampleRate * 0.5) continue
            val filter = BiquadFilter(
                sampleRate = sampleRate,
                frequency = band.frequency,
                gain = band.gain,
                q = band.q,
                filterType = band.filterType
            )
            totalDb += filter.magnitudeDbAt(freqHz)
        }
        return totalDb
    }
}
