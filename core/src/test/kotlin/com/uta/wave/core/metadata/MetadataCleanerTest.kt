package com.uta.wave.core.metadata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MetadataCleanerTest {

    @Test
    fun clean_stripsYouTubeVideoJunkWhilePreservingVersionClassification() {
        val result = MetadataCleaner.clean(
            rawTitle = "The Weeknd - Blinding Lights (Official Music Video) [4K] #shorts",
            rawArtist = "TheWeekndVEVO"
        )
        assertEquals("Blinding Lights", result.cleanTitle)
        assertEquals("The Weeknd", result.primaryArtist)
        assertEquals("Blinding Lights", result.toDisplayTitle())
        assertTrue(result.junkTags.isNotEmpty())
    }

    @Test
    fun clean_classifiesAcousticRemixSlowedLiveRemasterAndRadioEdit() {
        val live = MetadataCleaner.clean("Hotel California (Live at the Forum)", "Eagles - Topic")
        assertEquals("Hotel California", live.cleanTitle)
        assertEquals("Eagles", live.primaryArtist)
        assertEquals(VersionType.LIVE, live.version?.type)
        assertEquals("Hotel California (Live at the Forum)", live.toDisplayTitle())

        val remix = MetadataCleaner.clean("Summertime Sadness (Cedric Gervais Remix) [Official Audio]", "Lana Del Rey")
        assertEquals(VersionType.REMIX, remix.version?.type)
        assertEquals("Summertime Sadness", remix.cleanTitle)

        val acoustic = MetadataCleaner.clean("Creep (Acoustic) (Official Video)", "Radiohead")
        assertEquals(VersionType.ACOUSTIC, acoustic.version?.type)

        val slowed = MetadataCleaner.clean("After Dark (Slowed + Reverb)", "Mr.Kitty")
        assertEquals(VersionType.SLOWED, slowed.version?.type)

        val spedUp = MetadataCleaner.clean("Mockingbird (Sped Up) | TikTok Viral", "Eminem")
        assertEquals(VersionType.SPED_UP, spedUp.version?.type)

        val remaster = MetadataCleaner.clean("Bohemian Rhapsody (Remastered 2011)", "Queen")
        assertEquals(VersionType.REMASTER, remaster.version?.type)

        val radio = MetadataCleaner.clean("One More Time (Radio Edit)", "Daft Punk")
        assertEquals(VersionType.RADIO_EDIT, radio.version?.type)
    }

    @Test
    fun clean_extractsFeaturedArtistsFromTitleAndArtistStrings() {
        val result = MetadataCleaner.clean(
            rawTitle = "Stay (feat. Justin Bieber) [Official Video]",
            rawArtist = "The Kid LAROI & Justin Bieber Official"
        )
        assertEquals("Stay", result.cleanTitle)
        assertEquals("The Kid LAROI", result.primaryArtist)
        assertTrue(result.featuredArtists.any { it.contains("Justin Bieber", ignoreCase = true) })
        assertEquals(VersionType.entries.size, 13)
    }
}
