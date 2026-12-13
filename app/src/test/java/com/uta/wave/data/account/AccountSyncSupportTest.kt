package com.uta.wave.data.account

import com.uta.wave.data.innertube.InnerTubeClient
import com.uta.wave.data.innertube.TrackItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountSyncSupportTest {

    @Test
    fun buildLikeAndSubscribePayloads_matchWebRemixSchema() {
        val likeJson = InnerTubeClient.buildLikeVideoPayload("dQw4w9WgXcQ")
        assertEquals("dQw4w9WgXcQ", likeJson.getJSONObject("target").getString("videoId"))
        assertEquals("WEB_REMIX", likeJson.getJSONObject("context").getJSONObject("client").getString("clientName"))

        val subJson = InnerTubeClient.buildSubscribeChannelPayload("UC_test_channel")
        assertEquals("UC_test_channel", subJson.getJSONArray("channelIds").getString(0))
        assertEquals("WEB_REMIX", subJson.getJSONObject("context").getJSONObject("client").getString("clientName"))
    }

    @Test
    fun isRemoteSyncableTrack_filtersLocalAndContentUris() {
        val ytTrack = TrackItem("yt1", "abc123", "Title", "Artist", artworkUrl = "")
        val contentTrack = TrackItem("loc1", "content://media/external/audio/1", "Local", "Artist", artworkUrl = "")
        val fileTrack = TrackItem("loc2", "file:///storage/song.mp3", "File", "Artist", artworkUrl = "")
        val localIdTrack = TrackItem("local:42", "42", "Local", "Artist", artworkUrl = "")

        assertTrue(InnerTubeClient.isRemoteSyncableTrack(ytTrack))
        assertFalse(InnerTubeClient.isRemoteSyncableTrack(contentTrack))
        assertFalse(InnerTubeClient.isRemoteSyncableTrack(fileTrack))
        assertFalse(InnerTubeClient.isRemoteSyncableTrack(localIdTrack))
    }

    @Test
    fun extractCookieValue_parsesSapisidFromCookieHeader() {
        val cookie = "SID=xyz; SAPISID=test_sapi_val; __Secure-3PAPISID=backup_val"
        assertEquals("test_sapi_val", InnerTubeClient.extractCookieValue(cookie, "SAPISID"))
        assertEquals("backup_val", InnerTubeClient.extractCookieValue(cookie, "__Secure-3PAPISID"))
    }
}
