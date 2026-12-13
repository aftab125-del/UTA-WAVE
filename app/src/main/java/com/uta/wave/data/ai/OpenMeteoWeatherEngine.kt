package com.uta.wave.data.ai

import com.uta.wave.player.AppLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

data class WeatherCoordinates(
    val latitude: Double,
    val longitude: Double,
    val locationLabel: String
)

data class WeatherInfo(
    val temperatureC: Double,
    val feelsLikeC: Double,
    val condition: String,
    val conditionCode: Int,
    val humidity: Int,
    val windSpeedKmh: Double,
    val isDay: Boolean,
    val weatherEmoji: String,
    val locationLabel: String
) {
    val summaryBadgeText: String
        get() = "$weatherEmoji ${temperatureC.toInt()}°C • $condition • $locationLabel"
}

object OpenMeteoWeatherParser {

    fun mapWmoCodeToCondition(code: Int, isDay: Boolean): Pair<String, String> {
        return when (code) {
            0 -> if (isDay) "Sunny" to "☀️" else "Clear Sky" to "🌙"
            1 -> if (isDay) "Mostly Sunny" to "🌤️" else "Mostly Clear" to "🌙"
            2 -> "Partly Cloudy" to "⛅"
            3 -> "Overcast" to "☁️"
            45, 48 -> "Foggy & Mist" to "🌫️"
            51, 53, 55 -> "Drizzle" to "🌦️"
            56, 57 -> "Freezing Drizzle" to "🌧️"
            61 -> "Light Rain" to "🌧️"
            63 -> "Moderate Rain" to "🌧️"
            65 -> "Heavy Rain" to "🌧️"
            66, 67 -> "Freezing Rain" to "🌧️"
            71 -> "Light Snow" to "🌨️"
            73 -> "Moderate Snow" to "❄️"
            75, 77 -> "Heavy Snow" to "❄️"
            80, 81, 82 -> "Rain Showers" to "🌦️"
            85, 86 -> "Snow Showers" to "🌨️"
            95 -> "Thunderstorm" to "⛈️"
            96, 99 -> "Heavy Thunderstorm" to "⛈️"
            else -> if (isDay) "Clear" to "☀️" else "Clear Night" to "🌙"
        }
    }

    fun parseOpenMeteoForecastJson(rawJson: String, locationLabel: String): WeatherInfo? {
        if (rawJson.isBlank()) return null
        return runCatching {
            val current = JSONObject(rawJson).optJSONObject("current") ?: return@runCatching null
            if (!current.has("temperature_2m")) return@runCatching null

            val temp = current.optDouble("temperature_2m", 20.0)
            val feelsLike = current.optDouble("apparent_temperature", temp)
            val humidity = current.optInt("relative_humidity_2m", 50).coerceIn(0, 100)
            val isDay = current.optInt("is_day", 1) == 1
            val code = current.optInt("weather_code", 0)
            val wind = current.optDouble("wind_speed_10m", 0.0)
            val (condition, emoji) = mapWmoCodeToCondition(code, isDay)

            WeatherInfo(
                temperatureC = temp,
                feelsLikeC = feelsLike,
                condition = condition,
                conditionCode = code,
                humidity = humidity,
                windSpeedKmh = wind,
                isDay = isDay,
                weatherEmoji = emoji,
                locationLabel = locationLabel
            )
        }.getOrNull()
    }

    fun parseOpenMeteoGeocodingJson(rawJson: String): WeatherCoordinates? {
        if (rawJson.isBlank()) return null
        return runCatching {
            val results = JSONObject(rawJson).optJSONArray("results") ?: return@runCatching null
            if (results.length() == 0) return@runCatching null
            val first = results.optJSONObject(0) ?: return@runCatching null
            val lat = first.optDouble("latitude", Double.NaN)
            val lon = first.optDouble("longitude", Double.NaN)
            if (lat.isNaN() || lon.isNaN()) return@runCatching null
            val name = first.optString("name", "").trim()
            val country = first.optString("country_code", "").trim()
            val label = listOf(name, country).filter { it.isNotBlank() }.joinToString(", ")
                .ifBlank { "Selected Location" }
            WeatherCoordinates(latitude = lat, longitude = lon, locationLabel = label)
        }.getOrNull()
    }

    fun defaultCoordinatesForRegion(
        countryCode: String,
        timeZoneId: String? = TimeZone.getDefault().id
    ): WeatherCoordinates {
        val normCountry = countryCode.uppercase(Locale.ROOT).trim()
        val fromTz = when (timeZoneId.orEmpty()) {
            "Asia/Kolkata", "Asia/Calcutta" -> WeatherCoordinates(19.0760, 72.8777, "Mumbai")
            "Asia/Tokyo" -> WeatherCoordinates(35.6762, 139.6503, "Tokyo")
            "Asia/Seoul" -> WeatherCoordinates(37.5665, 126.9780, "Seoul")
            "Europe/London" -> WeatherCoordinates(51.5072, -0.1276, "London")
            "Europe/Berlin" -> WeatherCoordinates(52.5200, 13.4050, "Berlin")
            "Europe/Paris" -> WeatherCoordinates(48.8566, 2.3522, "Paris")
            "America/New_York" -> WeatherCoordinates(40.7128, -74.0060, "New York")
            "America/Los_Angeles" -> WeatherCoordinates(34.0522, -118.2437, "Los Angeles")
            "America/Toronto" -> WeatherCoordinates(43.6532, -79.3832, "Toronto")
            "America/Sao_Paulo" -> WeatherCoordinates(-23.5505, -46.6333, "Sao Paulo")
            "Australia/Sydney" -> WeatherCoordinates(-33.8688, 151.2093, "Sydney")
            else -> null
        }
        if (normCountry == "GLOBAL" && fromTz != null) return fromTz

        return when (normCountry) {
            "IN" -> WeatherCoordinates(19.0760, 72.8777, "Mumbai")
            "JP" -> WeatherCoordinates(35.6762, 139.6503, "Tokyo")
            "GB" -> WeatherCoordinates(51.5072, -0.1276, "London")
            "KR" -> WeatherCoordinates(37.5665, 126.9780, "Seoul")
            "DE" -> WeatherCoordinates(52.5200, 13.4050, "Berlin")
            "CA" -> WeatherCoordinates(43.6532, -79.3832, "Toronto")
            "BR" -> WeatherCoordinates(-23.5505, -46.6333, "Sao Paulo")
            "AU" -> WeatherCoordinates(-33.8688, 151.2093, "Sydney")
            "FR" -> WeatherCoordinates(48.8566, 2.3522, "Paris")
            else -> WeatherCoordinates(40.7128, -74.0060, "New York")
        }
    }

    fun buildWeatherMusicPrompt(weather: WeatherInfo): String {
        val code = weather.conditionCode
        val vibe = when {
            code in setOf(95, 96, 99) -> "Moody atmospheric dark electronics, dramatic storm synth & post-rock"
            code in setOf(51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82) ->
                if (weather.isDay) "Cozy rainy day indie acoustic, mellow R&B & jazzhop"
                else "Late night rain on glass lo-fi, downtempo soul & ambient piano"
            code in setOf(71, 73, 75, 77, 85, 86) -> "Crisp winter ambient electronica, warm acoustic folk & chamber indie"
            code in setOf(45, 48) -> "Dreamy ethereal dreampop, shoegaze & midnight synth"
            code in setOf(0, 1) && weather.temperatureC >= 24.0 && weather.isDay ->
                "Sun-soaked feel-good indie pop, nu-disco & coastal upbeat grooves"
            !weather.isDay -> "Clear night skyline chillwave, smooth R&B & nocturnal electronic"
            else -> "Breezy golden-hour alternative pop, soulful groove & melodic indie"
        }
        return "$vibe tailored for ${weather.temperatureC.toInt()}°C ${weather.condition.lowercase(Locale.ROOT)} in ${weather.locationLabel}"
    }

    fun buildKeylessFallbackQueries(prompt: String, weather: WeatherInfo?): List<String> {
        val base = buildList {
            val cleaned = prompt.replace(Regex("[^A-Za-z0-9\\s]"), " ")
                .trim()
                .take(48)
            if (cleaned.isNotBlank()) add("$cleaned music")
            if (weather != null) {
                when {
                    weather.conditionCode in 51..82 -> {
                        add("rainy day acoustic lofi")
                        add("mellow indie rain vibes")
                    }
                    weather.conditionCode >= 95 -> {
                        add("dark synthwave atmospheric")
                        add("cinematic thunderstorm electronics")
                    }
                    weather.conditionCode in 71..77 -> {
                        add("cozy winter acoustic folk")
                        add("snowy night ambient piano")
                    }
                    weather.isDay -> {
                        add("feel good sunny indie pop")
                        add("golden hour chill hits")
                    }
                    else -> {
                        add("late night rnb chillwave")
                        add("midnight drive electronic")
                    }
                }
            } else {
                add("$cleaned chill mix")
                add("atmospheric indie electronic")
            }
        }
        return base.map { it.trim() }.filter { it.isNotBlank() }.distinct().take(4)
    }
}

class OpenMeteoWeatherEngine(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
) {
    suspend fun geocodeCity(cityQuery: String): WeatherCoordinates? = withContext(Dispatchers.IO) {
        val clean = cityQuery.trim()
        if (clean.isBlank()) return@withContext null
        try {
            val encoded = URLEncoder.encode(clean, "UTF-8")
            val url = "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=1&language=en&format=json"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "UTA-Wave/1.0")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body?.string() ?: return@withContext null
                OpenMeteoWeatherParser.parseOpenMeteoGeocodingJson(body)
            }
        } catch (e: Exception) {
            AppLogger.w("Open-Meteo geocoding failed ($clean): ${e.message}")
            null
        }
    }

    suspend fun fetchCurrentWeather(coords: WeatherCoordinates): WeatherInfo? =
        withContext(Dispatchers.IO) {
            try {
                val url = String.format(
                    Locale.US,
                    "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,relative_humidity_2m,apparent_temperature,is_day,weather_code,wind_speed_10m",
                    coords.latitude,
                    coords.longitude
                )
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "UTA-Wave/1.0")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext null
                    val body = resp.body?.string() ?: return@withContext null
                    OpenMeteoWeatherParser.parseOpenMeteoForecastJson(body, coords.locationLabel)
                }
            } catch (e: Exception) {
                AppLogger.w("Open-Meteo forecast failed: ${e.message}")
                null
            }
        }

    suspend fun fetchWeatherForCityOrRegion(
        cityQuery: String?,
        countryCode: String
    ): WeatherInfo? {
        val coords = if (!cityQuery.isNullOrBlank()) {
            geocodeCity(cityQuery)
                ?: OpenMeteoWeatherParser.defaultCoordinatesForRegion(countryCode)
        } else {
            OpenMeteoWeatherParser.defaultCoordinatesForRegion(countryCode)
        }
        return fetchCurrentWeather(coords)
    }
}
