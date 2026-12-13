package com.uta.wave.data.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenMeteoWeatherParserTest {

    @Test
    fun parseOpenMeteoForecastJson_parsesRainAndDaytimeFields() {
        val raw = """
            {
              "current": {
                "temperature_2m": 18.7,
                "apparent_temperature": 17.5,
                "relative_humidity_2m": 88,
                "is_day": 0,
                "weather_code": 63,
                "wind_speed_10m": 14.2
              }
            }
        """.trimIndent()

        val info = OpenMeteoWeatherParser.parseOpenMeteoForecastJson(raw, "Tokyo")
        assertNotNull(info)
        assertEquals(18.7, info!!.temperatureC, 0.01)
        assertEquals(88, info.humidity)
        assertEquals(false, info.isDay)
        assertEquals("Moderate Rain", info.condition)
        assertEquals("Tokyo", info.locationLabel)

        val prompt = OpenMeteoWeatherParser.buildWeatherMusicPrompt(info)
        assertTrue(prompt.contains("Tokyo"))
        assertTrue(prompt.contains("rain", ignoreCase = true))
    }

    @Test
    fun parseOpenMeteoGeocodingJson_extractsCoordinatesAndLabel() {
        val geoJson = """
            {
              "results": [
                {
                  "name": "Mumbai",
                  "latitude": 19.0728,
                  "longitude": 72.8826,
                  "country_code": "IN"
                }
              ]
            }
        """.trimIndent()

        val coords = OpenMeteoWeatherParser.parseOpenMeteoGeocodingJson(geoJson)
        assertNotNull(coords)
        assertEquals(19.0728, coords!!.latitude, 0.001)
        assertEquals(72.8826, coords.longitude, 0.001)
        assertEquals("Mumbai, IN", coords.locationLabel)

        assertNull(OpenMeteoWeatherParser.parseOpenMeteoGeocodingJson("{}"))
    }

    @Test
    fun defaultCoordinatesAndFallbackQueries_areDeterministicAndNonEmpty() {
        val jp = OpenMeteoWeatherParser.defaultCoordinatesForRegion("JP", "America/New_York")
        assertEquals("Tokyo", jp.locationLabel)

        val tzGlobal = OpenMeteoWeatherParser.defaultCoordinatesForRegion("GLOBAL", "Europe/London")
        assertEquals("London", tzGlobal.locationLabel)

        val stormWeather = WeatherInfo(
            temperatureC = 14.0,
            feelsLikeC = 12.0,
            condition = "Thunderstorm",
            conditionCode = 95,
            humidity = 92,
            windSpeedKmh = 30.0,
            isDay = false,
            weatherEmoji = "⛈️",
            locationLabel = "London"
        )
        val queries = OpenMeteoWeatherParser.buildKeylessFallbackQueries("Midnight storm", stormWeather)
        assertTrue(queries.size >= 2)
        assertTrue(queries.any { it.contains("synth", ignoreCase = true) || it.contains("thunderstorm", ignoreCase = true) })
    }
}
