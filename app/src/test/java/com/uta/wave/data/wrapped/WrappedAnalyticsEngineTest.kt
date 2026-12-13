package com.uta.wave.data.wrapped

import com.uta.wave.data.innertube.TrackItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class WrappedAnalyticsEngineTest {

    private fun sample(
        id: String,
        title: String,
        artist: String,
        album: String? = null,
        tsMs: Long,
        durationSec: Int = 240,
        bpm: Float? = null
    ) = ListeningEventSample(
        track = TrackItem(
            id = id,
            videoId = id,
            title = title,
            artist = artist,
            album = album,
            artworkUrl = ""
        ),
        timestampMs = tsMs,
        durationSeconds = durationSec,
        bpm = bpm
    )

    @Test
    fun inferGenreBuckets_computesRealPercentagesWithoutHardcodedDefaults() {
        val baseTs = 1_760_000_000_000L
        assertTrue(WrappedAnalyticsEngine.inferGenreBuckets(emptyList()).isEmpty())

        val events = listOf(
            sample("1", "Rainy Lofi Beats", "Chillhop", tsMs = baseTs, durationSec = 300),
            sample("2", "Neon Synthwave Drive", "Gunship", tsMs = baseTs + 1000, durationSec = 300),
            sample("3", "Midnight Study Lofi", "Kuma", tsMs = baseTs + 2000, durationSec = 600)
        )
        val styles = WrappedAnalyticsEngine.inferGenreBuckets(events)
        assertEquals(2, styles.size)
        assertEquals("Lo-Fi & Chill", styles[0].first)
        assertEquals(75, styles[0].second)
        assertEquals("Synthwave & Electronic", styles[1].first)
        assertEquals(25, styles[1].second)
        assertEquals(100, styles.sumOf { it.second })
    }

    @Test
    fun computeStyleGrowthPercent_computesPositiveAndNegativeDeltas() {
        val ts = 1_760_000_000_000L
        val cur = listOf(sample("a", "Pop", "A", tsMs = ts, durationSec = 1800)) // 30m
        val prev = listOf(sample("a", "Pop", "A", tsMs = ts, durationSec = 1200)) // 20m
        assertEquals(50, WrappedAnalyticsEngine.computeStyleGrowthPercent(cur, prev))

        val drop = listOf(sample("a", "Pop", "A", tsMs = ts, durationSec = 600)) // 10m
        assertEquals(-50, WrappedAnalyticsEngine.computeStyleGrowthPercent(drop, prev))
        assertEquals(0, WrappedAnalyticsEngine.computeStyleGrowthPercent(emptyList(), prev))
    }

    @Test
    fun buildWrappedReport_computesConsecutiveStreakNightFrequencyAndLeaderboards() {
        // UTC midnight timestamps for 3 consecutive days at 23:00 UTC
        val dayMs = 86_400_000L
        val d0 = 20_300L * dayMs + 23L * 3_600_000L
        val d1 = 20_301L * dayMs + 23L * 3_600_000L
        val d2 = 20_302L * dayMs + 23L * 3_600_000L

        val events = listOf(
            sample("s1", "Midnight Lofi", "Aria", "Night Tape", tsMs = d0, durationSec = 300),
            sample("s1", "Midnight Lofi", "Aria", "Night Tape", tsMs = d1, durationSec = 300),
            sample("s2", "Starlight Synth", "Aria", "Night Tape", tsMs = d2, durationSec = 600),
            sample("s3", "Rock Anthem", "Blaze", "Arena", tsMs = d2 + 120_000L, durationSec = 300)
        )

        val report = WrappedAnalyticsEngine.buildWrappedReport(
            range = WrappedTimeRange.THIS_YEAR,
            yearLabel = "2026",
            events = events,
            podcastMinutes = 12L,
            timeZone = TimeZone.getTimeZone("UTC")
        )

        assertFalse(report.isEmpty)
        assertEquals(25L, report.totalMinutes)
        assertEquals(4, report.totalPlays)
        assertEquals(3, report.circadian.activeDaysCount)
        assertEquals(3, report.circadian.longestStreakDays)
        assertEquals(23, report.circadian.peakHour)
        assertEquals(SoundStatusType.NIGHT_FREQUENCY, report.soundStatus)
        assertEquals("Aria", report.topArtists.first().first)
        assertEquals(3, report.topArtists.first().second)
        assertEquals("Night Tape", report.topAlbums.first().first)
        assertEquals(12L, report.podcastMinutes)
    }
}
