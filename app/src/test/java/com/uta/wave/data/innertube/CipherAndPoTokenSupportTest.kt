package com.uta.wave.data.innertube

import com.uta.wave.data.innertube.cipher.CipherDeobfuscator
import com.uta.wave.data.innertube.cipher.FunctionNameExtractor
import com.uta.wave.data.innertube.cipher.PlayerConfigParser
import com.uta.wave.data.innertube.cipher.PlayerConfigStore
import com.uta.wave.data.innertube.cipher.RendererRecoveryPolicy
import com.uta.wave.data.innertube.potoken.parseChallengeData
import com.uta.wave.data.innertube.potoken.parseIntegrityTokenData
import com.uta.wave.data.innertube.potoken.u8ToBase64
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CipherAndPoTokenSupportTest {

    @Test
    fun playerConfigParser_validatesSchemaSecurityBoundsAndAliases() {
        val validJson = """
            {
              "schemaVersion": 1,
              "players": {
                "9c249f6f": { "sig": "Tl(48,5831,INPUT)", "nClass": "W_", "sts": 20602, "aliases": ["a6fc27c5"] },
                "badhash": { "sig": "Tl(1,2,INPUT)", "nClass": "W_", "sts": 20602 },
                "deadbeef": { "sig": "eval(INPUT)", "nClass": "W_", "sts": 20602 }
              }
            }
        """.trimIndent()

        val parsed = PlayerConfigParser.parse(validJson)
        assertTrue(parsed is PlayerConfigParser.ParseResult.Success)
        val success = parsed as PlayerConfigParser.ParseResult.Success
        assertNotNull(success.configs["9c249f6f"])
        assertNotNull(success.configs["a6fc27c5"])
        assertEquals(20602, success.configs["a6fc27c5"]?.signatureTimestamp)
        assertEquals(listOf("badhash", "deadbeef"), success.skippedEntries.sorted())
        assertTrue(success.configs["9c249f6f"]?.nJsExpression?.contains("new g.W_") == true)

        val duplicateAliasJson = """
            {
              "schemaVersion": 1,
              "players": {
                "9c249f6f": { "sig": "Tl(48,5831,INPUT)", "nClass": "W_", "sts": 20602, "aliases": ["a6fc27c5"] },
                "a6fc27c5": { "sig": "Qp(1,2,INPUT)", "nClass": "W1", "sts": 20606 }
              }
            }
        """.trimIndent()
        assertTrue(PlayerConfigParser.parse(duplicateAliasJson) is PlayerConfigParser.ParseResult.Failure)
    }

    @Test
    fun rendererRecoveryPolicy_opensBackoffAndRecoversAfterWindowOrSuccess() {
        val policy = RendererRecoveryPolicy(maxConsecutiveFailures = 3, backoffMs = 60_000L)
        assertTrue(policy.shouldAttempt(1_000L))
        policy.onFailure(1_000L)
        policy.onFailure(2_000L)
        assertTrue(policy.shouldAttempt(3_000L))

        policy.onFailure(4_000L)
        assertFalse(policy.shouldAttempt(10_000L))
        assertTrue(policy.shouldAttempt(64_000L))

        policy.onSuccess()
        assertEquals(0, policy.consecutiveFailures)
        assertTrue(policy.shouldAttempt(65_000L))
    }

    @Test
    fun functionNameExtractor_usesValidatedConfigFirstAndExtractsSts() {
        PlayerConfigStore.setTableForTest(
            mapOf(
                "9c249f6f" to FunctionNameExtractor.HardcodedPlayerConfig(
                    sigFuncName = "_expr_sig",
                    sigConstantArg = null,
                    sigJsExpression = "Tl(48,5831,INPUT)",
                    nFuncName = "_expr_n",
                    nArrayIndex = null,
                    nConstantArgs = null,
                    nJsExpression = "W_(INPUT)",
                    signatureTimestamp = 20602
                )
            )
        )
        val fakePlayer = """var x = {signatureTimestamp: 20699, url: "/s/player/9c249f6f/player_ias.vflset/en_GB/base.js"};"""
        val analysis = FunctionNameExtractor.analyzePlayerJs(fakePlayer)
        assertEquals("9c249f6f", analysis.playerHash)
        assertEquals(20699, analysis.signatureTimestamp)
        assertTrue(analysis.sigInfo?.isHardcoded == true)
        assertEquals("Tl(48,5831,INPUT)", analysis.sigInfo?.jsExpression)

        val params = CipherDeobfuscator.parseQueryParamsJvm("s=abc%3D1&sp=sig&url=https%3A%2F%2Fexample.com%2Fplayback%3Fitag%3D251")
        assertEquals("abc=1", params["s"])
        assertEquals("sig", params["sp"])
        assertEquals("https://example.com/playback?itag=251", params["url"])
    }

    @Test
    fun javaScriptUtil_parsesBotGuardChallengeAndConvertsPoTokenBytes() {
        assertEquals("YWJj", u8ToBase64("97,98,99"))

        val rawChallenge = """[[ "msg-1", ["script();"], null, "hash-abc", "prog-xyz", "bgGlobal", null, "exp-blob" ]]"""
        val parsedChallenge = JSONObject(parseChallengeData(rawChallenge))
        assertEquals("msg-1", parsedChallenge.getString("messageId"))
        assertEquals("hash-abc", parsedChallenge.getString("interpreterHash"))
        assertEquals("prog-xyz", parsedChallenge.getString("program"))
        assertEquals("bgGlobal", parsedChallenge.getString("globalName"))
        assertEquals("script();", parsedChallenge.getJSONObject("interpreterJavascript").getString("privateDoNotAccessOrElseSafeScriptWrappedValue"))

        val (tokenJs, ttlSec) = parseIntegrityTokenData("""["YWJj", 3600]""")
        assertEquals("new Uint8Array([97,98,99])", tokenJs)
        assertEquals(3600L, ttlSec)

        assertNull(StreamNetworkConfig.parseProxySpec(""))
        val proxy = StreamNetworkConfig.parseProxySpec("socks5://127.0.0.1:1080")
        assertNotNull(proxy)
    }
}
