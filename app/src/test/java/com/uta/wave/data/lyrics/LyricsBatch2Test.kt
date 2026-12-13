package com.uta.wave.data.lyrics

import com.uta.wave.data.lyrics.providers.KuGouLyricsProvider
import com.uta.wave.data.lyrics.providers.SimpMusicLyricsProvider
import com.uta.wave.data.lyrics.providers.YouTubeMusicLyricsProvider
import com.uta.wave.data.lyrics.providers.YouTubeSubtitleLyricsProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class LyricsBatch2Test {

    @Test
    fun simpMusic_selectsClosestDurationAndPrefersRichSync() {
        val json = """
            {
              "type": "success",
              "data": [
                {"durationSeconds": 180, "syncedLyrics": "[00:01.00]Old version"},
                {"durationSeconds": 211, "richSyncLyrics": "[00:02.000]<00:02.000>Best <00:02.500>match", "syncedLyrics": "[00:02.00]Best match"}
              ]
            }
        """.trimIndent()

        val result = SimpMusicLyricsProvider.parseApiResponse(json, targetDurationSec = 210)
        assertNotNull(result)
        assertTrue(result!!.hasWordSync)
        assertEquals("Best match", result.lines.first().text)
        assertEquals(2, result.lines.first().words.size)
    }

    @Test
    fun kugou_decodesBase64AndStripsCreditMetadataLines() {
        val raw = """
            [00:00.00]作词 : Lyricist
            [00:01.00]作曲 : Composer
            [00:12.50]First real line
            [00:14.00]Second real line
            [00:15.00]She said: stay
            [00:16.00]Third real line
            [00:18.00]Fourth real line
            [03:40.00]制作人 : Producer
        """.trimIndent()
        val encoded = Base64.getEncoder().encodeToString(raw.toByteArray(Charsets.UTF_8))

        val normalized = KuGouLyricsProvider.decodeAndNormalizeLrc(encoded)
        val lines = normalized.lines()
        assertEquals(5, lines.size)
        assertEquals("[00:12.50]First real line", lines[0])
        assertEquals("[00:15.00]She said: stay", lines[2])
        assertEquals("[00:18.00]Fourth real line", lines[4])
    }

    @Test
    fun youtubeSubtitleAndYouTubeMusic_parseTranscriptAndBrowseResponses() {
        val transcriptJson = """
            {
              "actions": [{
                "updateEngagementPanelAction": {
                  "content": {
                    "transcriptRenderer": {
                      "body": {
                        "transcriptBodyRenderer": {
                          "cueGroups": [
                            {"transcriptCueGroupRenderer": {"cues": [{"transcriptCueRenderer": {"startOffsetMs": "4200", "cue": {"simpleText": "♪ Hello subtitle ♪"}}}]}}
                          ]
                        }
                      }
                    }
                  }
                }
              }]
            }
        """.trimIndent()
        val subResult = YouTubeSubtitleLyricsProvider.parseTranscriptJson(transcriptJson)
        assertNotNull(subResult)
        assertTrue(subResult!!.isSynced)
        assertEquals(4200L, subResult.lines.first().timestampMs)
        assertEquals("Hello subtitle", subResult.lines.first().text)

        val nextJson = """
            {
              "contents": {
                "singleColumnMusicWatchNextResultsRenderer": {
                  "tabbedRenderer": {
                    "watchNextTabbedResultsRenderer": {
                      "tabs": [
                        {"tabRenderer": {"title": "Up next"}},
                        {"tabRenderer": {"title": "Lyrics", "endpoint": {"browseEndpoint": {"browseId": "MPLYt12345"}}}}
                      ]
                    }
                  }
                }
              }
            }
        """.trimIndent()
        assertEquals("MPLYt12345", YouTubeMusicLyricsProvider.extractLyricsBrowseId(nextJson))

        val browseJson = """
            {
              "contents": {
                "sectionListRenderer": {
                  "contents": [{
                    "musicDescriptionShelfRenderer": {
                      "description": {"runs": [{"text": "Plain verse 1\n"}, {"text": "Plain verse 2"}]}
                    }
                  }]
                }
              }
            }
        """.trimIndent()
        val ytmResult = YouTubeMusicLyricsProvider.parseBrowseLyricsJson(browseJson)
        assertNotNull(ytmResult)
        assertFalse(ytmResult!!.isSynced)
        assertEquals(2, ytmResult.lines.size)
    }
}
