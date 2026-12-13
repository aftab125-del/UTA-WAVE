package com.uta.wave.auto

import com.uta.wave.data.innertube.TrackItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoBrowseAndArtworkTest {

    @Test
    fun signedArtworkPath_validatesSignatureAndRejectsTampering() {
        val secret = "0123456789abcdef0123456789abcdef".toByteArray()
        val url = "https://lh3.googleusercontent.com/cover/sample-art.jpg?w=544"
        val encoded = AutoArtwork.encodeUrlSegment(url.toByteArray(Charsets.UTF_8))
        val sig = AutoArtwork.signWithSecret(secret, url)

        val verified = AutoArtwork.parseAndVerifyPathSegments(
            scheme = "content",
            uriAuthority = "com.uta.wave.artwork",
            expectedAuthority = "com.uta.wave.artwork",
            segments = listOf("art", encoded, sig),
            secret = secret
        )
        assertEquals(url, verified)

        // Wrong signature must be rejected
        assertNull(
            AutoArtwork.parseAndVerifyPathSegments(
                scheme = "content",
                uriAuthority = "com.uta.wave.artwork",
                expectedAuthority = "com.uta.wave.artwork",
                segments = listOf("art", encoded, "0000000000000000"),
                secret = secret
            )
        )

        // Wrong authority must be rejected
        assertNull(
            AutoArtwork.parseAndVerifyPathSegments(
                scheme = "content",
                uriAuthority = "com.other.app.artwork",
                expectedAuthority = "com.uta.wave.artwork",
                segments = listOf("art", encoded, sig),
                secret = secret
            )
        )

        // Non-http URL inside segment must be rejected
        val fileUrl = "file:///data/data/com.uta.wave/secret"
        val badSig = AutoArtwork.signWithSecret(secret, fileUrl)
        assertNull(
            AutoArtwork.parseAndVerifyPathSegments(
                scheme = "content",
                uriAuthority = "com.uta.wave.artwork",
                expectedAuthority = "com.uta.wave.artwork",
                segments = listOf("art", AutoArtwork.encodeUrlSegment(fileUrl.toByteArray()), badSig),
                secret = secret
            )
        )

        assertTrue(AutoArtwork.isAutomotivePackage("com.google.android.projection.gearhead"))
        assertFalse(AutoArtwork.isAutomotivePackage("com.example.random"))
    }

    @Test
    fun browseTreeIdCodecsAndTargets_roundTripWithSlashesAndSpaces() {
        val plId = "pl/rock & metal/2026"
        val plNode = AutoBrowseTree.encodePlaylistNodeId(plId)
        assertEquals(plId, AutoBrowseTree.decodePlaylistId(plNode))

        val showId = "MPSP/tech-talk"
        val showNode = AutoBrowseTree.encodePodcastShowNodeId(showId)
        assertEquals(showId, AutoBrowseTree.decodePodcastShowId(showNode))

        val scopedId = AutoBrowseTree.encodeTrackId(plNode, "youtube:vid/123")
        val parsedScoped = AutoBrowseTree.parsePlayTarget(scopedId, null) as? AutoBrowseTree.AutoPlayTarget.ScopedTrack
        assertNotNull(parsedScoped)
        assertEquals(plNode, parsedScoped!!.scope)
        assertEquals("youtube:vid/123", parsedScoped.trackId)

        val searchId = AutoBrowseTree.encodeSearchTrackId("AC/DC live", "vid_acdc")
        val parsedSearch = AutoBrowseTree.parsePlayTarget(searchId, null) as? AutoBrowseTree.AutoPlayTarget.SearchTrack
        assertNotNull(parsedSearch)
        assertEquals("AC/DC live", parsedSearch!!.query)
        assertEquals("vid_acdc", parsedSearch.trackId)

        val shuffleNode = AutoBrowseTree.encodeShuffleNodeId(AutoBrowseTree.LIKED)
        val parsedShuffle = AutoBrowseTree.parsePlayTarget(shuffleNode, null) as? AutoBrowseTree.AutoPlayTarget.ShuffleScope
        assertEquals(AutoBrowseTree.LIKED, parsedShuffle?.scope)

        val voice = AutoBrowseTree.parsePlayTarget("", "Night Dancer") as? AutoBrowseTree.AutoPlayTarget.VoiceQuery
        assertEquals("Night Dancer", voice?.query)
    }

    @Test
    fun searchMergeAndPagination_prioritizeExactMatchesAndDeduplicate() {
        fun tr(id: String, vid: String, title: String, artist: String) =
            TrackItem(id = id, videoId = vid, title = title, artist = artist, artworkUrl = "")

        val local = listOf(
            tr("l1", "v1", "Starlight", "Muse"),
            tr("l2", "v2", "Starlight Acoustic", "Some Cover Artist")
        )
        val online = listOf(
            tr("o1", "v1", "Starlight", "Muse"), // duplicate of exact local match
            tr("o2", "v3", "Starlight Express", "Various"),
            tr("o3", "v4", "Starboy", "The Weeknd"),
            tr("o4", "v5", "Starry Night", "Artist 5"),
            tr("o5", "v6", "Starfall", "Artist 6"),
            tr("o6", "v7", "Starstruck", "Artist 7")
        )

        val merged = AutoBrowseTree.mergeAndRankSearchTracks("Starlight", local, online)
        assertEquals(listOf("v1", "v3", "v4", "v5", "v6", "v2", "v7"), merged.map { it.videoId })

        assertEquals(listOf("v1", "v3"), AutoBrowseTree.paginate(merged, page = 0, pageSize = 2).map { it.videoId })
        assertEquals(listOf("v4", "v5"), AutoBrowseTree.paginate(merged, page = 1, pageSize = 2).map { it.videoId })
        assertTrue(AutoBrowseTree.paginate(merged, page = 5, pageSize = 2).isEmpty())
    }
}
