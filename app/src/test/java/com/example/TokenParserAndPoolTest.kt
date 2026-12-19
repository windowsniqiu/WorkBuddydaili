package com.example

import com.example.data.ProxyConfig
import com.example.data.TokenEntity
import com.example.data.TokenParser
import com.example.data.TokenStatus
import com.example.proxy.TokenPoolManager
import com.example.proxy.UpstreamClient
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenParserAndPoolTest {

    @Test
    fun parseWorkBuddyJsonObject_extractsMetadata() {
        val json = """
            {
              "accessToken": "wb_test_access_token_value_1234567890",
              "refreshToken": "wb_test_refresh_value_0987654321",
              "account": {
                "uid": "user_1001",
                "nickname": "DevAccount",
                "enterpriseId": "ent_99"
              }
            }
        """.trimIndent()
        val res = TokenParser.parse(json, "workbuddy-1001.json")
        assertEquals(1, res.tokens.size)
        assertEquals("DevAccount", res.tokens[0].label)
        assertEquals("user_1001", res.tokens[0].uid)
        assertEquals("ent_99", res.tokens[0].enterpriseId)
        assertEquals("wb_test_access_token_value_1234567890", res.tokens[0].accessToken)
    }

    @Test
    fun parseMixedTextLines_handlesCommentsEnvBearerAndDuplicates() {
        val text = """
            # comment line
            WORKBUDDY_ACCESS_TOKEN=token_alpha_1111222233334444
            Bearer token_beta_1111222233334444
            AccountGamma:token_gamma_1111222233334444
            token_alpha_1111222233334444
            short
        """.trimIndent()
        val res = TokenParser.parse(text, "batch.txt")
        assertEquals(3, res.tokens.size)
        assertEquals(1, res.duplicateInBatch)
        assertTrue(res.skippedLines >= 1)
        assertEquals("AccountGamma", res.tokens.first { it.accessToken.contains("gamma") }.label)
    }

    @Test
    fun maskToken_hidesMiddleCharacters() {
        val masked = TokenParser.maskToken("eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9")
        assertTrue(masked.startsWith("eyJhbG"))
        assertTrue(masked.endsWith("VCJ9"))
        assertTrue(masked.contains("••••"))
        assertFalse(masked.contains("UzI1Ni"))
    }

    @Test
    fun roundRobin_cyclesAcrossActiveTokensAndSkipsExpired() = runTest {
        val now = 1_750_000_000_000L
        val pool = TokenPoolManager(repository = null)
        pool.setTokensForTest(
            listOf(
                makeToken(1, "A", expiresAtMs = now + 60_000L),
                makeToken(2, "B", expiresAtMs = now - 1_000L), // expired
                makeToken(3, "C", enabled = false, status = TokenStatus.DISABLED),
                makeToken(4, "D", expiresAtMs = now + 60_000L)
            )
        )

        val first = pool.selectNextToken(nowMs = now)
        val second = pool.selectNextToken(nowMs = now)
        val third = pool.selectNextToken(nowMs = now)

        assertEquals("A", first?.label)
        assertEquals("D", second?.label)
        assertEquals("A", third?.label)
    }

    @Test
    fun autoEvictOn401_andCooldownRecoverOn429() = runTest {
        val now = 1_750_000_000_000L
        val pool = TokenPoolManager(repository = null)
        val cfg = ProxyConfig(evictOnUnauthorized = true, rateLimitCooldownSeconds = 30)
        pool.setTokensForTest(
            listOf(
                makeToken(1, "Tok1"),
                makeToken(2, "Tok2")
            )
        )

        // 401 should immediately evict Tok1
        val failover401 = pool.recordTokenFailure(1, 401, 50, "Unauthorized", cfg, nowMs = now)
        assertTrue(failover401)
        val after401 = pool.getSnapshotTokens().first { it.id == 1L }
        assertEquals(TokenStatus.INVALID, after401.status)

        // 429 should put Tok2 into COOLDOWN
        val failover429 = pool.recordTokenFailure(2, 429, 80, "Too Many Requests", cfg, nowMs = now)
        assertTrue(failover429)
        assertNull(pool.selectNextToken(nowMs = now + 5_000L))

        // After 31s cooldown expires, Tok2 auto-recovers
        val recovered = pool.selectNextToken(nowMs = now + 31_000L)
        assertEquals("Tok2", recovered?.label)
    }

    @Test
    fun upstreamValidation_blocksMetadataAndSelfLoop() {
        val client = UpstreamClient()
        assertNotNull(client.validateUpstreamUrl("http://169.254.169.254/latest", 8321))
        assertNotNull(client.validateUpstreamUrl("http://127.0.0.1:8321", 8321))
        assertNotNull(client.validateUpstreamUrl("http://example.com", 8321))
        assertNull(client.validateUpstreamUrl("https://copilot.tencent.com", 8321))
    }

    @Test
    fun workBuddyAuthClient_parsesStatePendingAndSuccess() {
        val auth = com.example.proxy.WorkBuddyAuthClient()
        val stateJson = """{"code":0,"data":{"state":"st_abc123","authUrl":"https://copilot.tencent.com/login?state=st_abc123"}}"""
        val session = auth.parseStateResponse(stateJson, "https://copilot.tencent.com")
        assertNotNull(session)
        assertEquals("st_abc123", session?.state)
        assertEquals("https://copilot.tencent.com/login?state=st_abc123", session?.authUrl)

        // Reject unsafe javascript: authUrl
        val badJson = """{"state":"st_bad","authUrl":"javascript:alert(1)"}"""
        assertNull(auth.parseStateResponse(badJson, "https://copilot.tencent.com"))

        // Pending code 11217
        val pendingJson = """{"code":11217,"message":"pending authorization"}"""
        val pending = auth.parseTokenPollResponse(pendingJson, "https://copilot.tencent.com")
        assertTrue(pending is com.example.proxy.BrowserLoginPollResult.Pending)

        // Success token payload
        val okJson = """{"code":0,"data":{"accessToken":"wb_browser_token_1234567890","refreshToken":"wb_ref_9876543210","account":{"uid":"u_77","nickname":"BrowserUser"}}}"""
        val success = auth.parseTokenPollResponse(okJson, "https://copilot.tencent.com")
        assertTrue(success is com.example.proxy.BrowserLoginPollResult.Success)
        val tok = (success as com.example.proxy.BrowserLoginPollResult.Success).token
        assertEquals("BrowserUser", tok.label)
        assertEquals("u_77", tok.uid)
    }

    @Test
    fun upstreamClient_extractsModelsFromMultipleSchemas() {
        val client = UpstreamClient()
        val openAiJson = """{"object":"list","data":[{"id":"deepseek-v3","object":"model"},{"id":"glm-5"}]}"""
        assertEquals(listOf("deepseek-v3", "glm-5"), client.extractModelIdsFromJson(openAiJson))

        val nestedJson = """{"code":0,"data":{"models":[{"name":"kimi-k2.5"},{"modelId":"hy3"}]}}"""
        assertEquals(listOf("kimi-k2.5", "hy3"), client.extractModelIdsFromJson(nestedJson))

        assertTrue(client.extractModelIdsFromJson("not-json").isEmpty())
        assertTrue(UpstreamClient.DEFAULT_WORKBUDDY_MODELS.contains("deepseek-v3"))
    }

    @Test
    fun upstreamClient_normalizesDomainAndRealmSplit() {
        val client = UpstreamClient()
        assertEquals("copilot.tencent.com", client.extractDomainHost("https://copilot.tencent.com/v2/chat"))
        assertEquals("www.workbuddy.ai", client.extractDomainHost("https://www.workbuddy.ai"))
        assertEquals("https://www.codebuddy.cn", client.resolveBillingBaseUrl("https://copilot.tencent.com"))
        assertEquals("https://www.workbuddy.ai", client.resolveBillingBaseUrl("https://www.workbuddy.ai"))
        assertFalse(client.isInternationalRealm("https://copilot.tencent.com"))
        assertTrue(client.isInternationalRealm("https://www.codebuddy.ai"))
    }

    @Test
    fun upstreamClient_parsesBalanceResponseAndFormatsCredits() {
        val client = UpstreamClient()
        val tencentCloudJson = """
            {
              "code": 0,
              "data": {
                "Response": {
                  "Data": {
                    "Accounts": [
                      {
                        "PackageName": "体验包",
                        "CycleCapacityRemain": 120.5,
                        "CycleCapacitySize": 500,
                        "CycleEndTime": "2027-01-15 23:59:59",
                        "Status": 1
                      },
                      {
                        "PackageName": "加油包",
                        "CapacityRemain": 80,
                        "CapacitySize": 100,
                        "ExpireTime": "2026-12-31 00:00:00",
                        "Status": 1
                      },
                      {
                        "PackageName": "已过期包",
                        "CapacityRemain": 999,
                        "CapacitySize": 1000,
                        "Status": 2
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()
        val info = client.parseBalanceResponse(tencentCloudJson)
        assertNotNull(info)
        requireNotNull(info)
        assertTrue(info.ok)
        assertEquals(2, info.packages.size)
        assertEquals(200.5, info.totalRemain, 0.001)
        assertEquals(600.0, info.totalCapacity, 0.001)
        assertEquals("2026-12-31", info.earliestExpireShort)

        val flatJson = """{"code":0,"data":{"creditBalance":42.25}}"""
        val flatInfo = client.parseBalanceResponse(flatJson)
        assertNotNull(flatInfo)
        requireNotNull(flatInfo)
        assertTrue(flatInfo.ok)
        assertEquals(42.25, flatInfo.totalRemain, 0.001)
        assertEquals("42.25", UpstreamClient.formatCredits(flatInfo.totalRemain))
        assertEquals("500", UpstreamClient.formatCredits(500.0))
        assertEquals("120.5", UpstreamClient.formatCredits(120.50))
    }

    @Test
    fun protocolAdapter_forcesStreamNormalizesDeveloperAndLeadingSystem() {
        val raw = """
            {
              "model": "deepseek-v3",
              "stream": false,
              "max_completion_tokens": 512,
              "store": true,
              "messages": [
                {"role": "developer", "content": "be concise"},
                {"role": "user", "content": "hi"},
                {"role": "assistant", "content": "hello"}
              ]
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val adapted = com.example.proxy.WorkBuddyProtocolAdapter.adaptRequest(
            method = "POST",
            incomingPath = "/v1/chat/completions",
            query = null,
            rawBody = raw,
            rewriteV1ToV2 = true
        )
        assertEquals(com.example.proxy.ClientApiDialect.OPENAI_CHAT, adapted.dialect)
        assertFalse(adapted.clientWantsStream)
        assertEquals("/v2/chat/completions", adapted.targetPath)

        val json = adapted.upstreamBody.toString(Charsets.UTF_8)
        assertTrue(json.contains("\"stream\":true"))
        assertTrue(json.contains("\"max_tokens\":512"))
        assertFalse(json.contains("max_completion_tokens"))
        assertFalse(json.contains("\"developer\""))
        assertTrue(json.contains("\"role\":\"system\""))
        assertFalse(json.contains("\"reasoning_content\""))
        assertFalse(json.contains("\"store\""))

        // Assistant with tool_calls should receive reasoning_content backfill; multiple system/developer merged
        val withTools = """
            {
              "model": "auto",
              "messages": [
                {"role": "system", "content": "rule 1"},
                {"role": "developer", "content": "rule 2"},
                {"role": "user", "content": "hi"},
                {"role": "assistant", "content": "", "tool_calls": [{"id": "c1", "type": "function", "function": {"name": "f", "arguments": "{}"}}]}
              ]
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val withToolsJson = com.example.proxy.WorkBuddyProtocolAdapter.adaptRequest(
            "POST", "/v1/chat/completions", null, withTools, true
        ).upstreamBody.toString(Charsets.UTF_8)
        assertTrue(withToolsJson.contains("rule 1\\n\\nrule 2"))
        assertTrue(withToolsJson.contains("\"reasoning_content\":\"\""))
        assertTrue(
            com.example.proxy.WorkBuddyProtocolAdapter.extractEmbeddedError("""{"code":11128,"msg":"request illegal"}""")
                ?.contains("11128") == true
        )

        // Leading system message injected when first message is user
        val userOnly = """{"model":"auto","messages":[{"role":"user","content":"ping"}]}""".toByteArray(Charsets.UTF_8)
        val adaptedUserOnly = com.example.proxy.WorkBuddyProtocolAdapter.adaptRequest(
            "POST", "/chat/completions", null, userOnly, true
        )
        val userOnlyJson = adaptedUserOnly.upstreamBody.toString(Charsets.UTF_8)
        assertEquals("/v2/chat/completions", adaptedUserOnly.targetPath)
        assertTrue(userOnlyJson.contains("\"role\":\"system\""))
        assertTrue(userOnlyJson.indexOf("\"role\":\"system\"") < userOnlyJson.indexOf("\"role\":\"user\""))
    }

    @Test
    fun protocolAdapter_aggregatesSseAndConvertsAnthropicAndResponses() {
        val sse = """
            data: {"id":"chatcmpl-123","model":"deepseek-v3","created":1735689600,"choices":[{"index":0,"delta":{"reasoning_content":"think "},"finish_reason":null}]}

            data: {"id":"chatcmpl-123","model":"deepseek-v3","created":1735689600,"choices":[{"index":0,"delta":{"content":"hello "},"finish_reason":null}]}

            data: {"id":"chatcmpl-123","model":"deepseek-v3","created":1735689600,"choices":[{"index":0,"delta":{"content":"world"},"finish_reason":"stop"}],"usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15}}

            data: [DONE]
        """.trimIndent()

        val agg = com.example.proxy.WorkBuddyProtocolAdapter.aggregateSseStream(sse, "deepseek-v3")
        assertEquals("hello world", agg.content)
        assertEquals("think ", agg.reasoningContent)
        assertEquals("stop", agg.finishReason)

        val openAiJson = com.example.proxy.WorkBuddyProtocolAdapter.toOpenAiChatJson(agg)
        assertTrue(openAiJson.contains("\"object\":\"chat.completion\""))
        assertTrue(openAiJson.contains("hello world"))
        assertTrue(openAiJson.contains("\"reasoning_content\":\"think \""))

        val anthJson = com.example.proxy.WorkBuddyProtocolAdapter.toAnthropicMessageJson(agg)
        assertTrue(anthJson.contains("\"type\":\"message\""))
        assertTrue(anthJson.contains("\"type\":\"thinking\""))
        assertTrue(anthJson.contains("\"stop_reason\":\"end_turn\""))

        val respJson = com.example.proxy.WorkBuddyProtocolAdapter.toOpenAiResponsesJson(agg)
        assertTrue(respJson.contains("\"object\":\"response\""))
        assertTrue(respJson.contains("\"output_text\":\"hello world\""))
    }

    @Test
    fun upstreamClient_resolvesBareHostDomain() {
        val client = UpstreamClient()
        val cfg = ProxyConfig(upstreamBaseUrl = "https://copilot.tencent.com")
        val intlToken = makeToken(10, "intl").copy(domain = "www.workbuddy.ai")
        assertEquals("https://www.workbuddy.ai", client.resolveBaseUrlForToken(intlToken, cfg))
    }

    private fun makeToken(
        id: Long,
        label: String,
        enabled: Boolean = true,
        status: TokenStatus = TokenStatus.ACTIVE,
        expiresAtMs: Long? = null
    ): TokenEntity = TokenEntity(
        id = id,
        label = label,
        accessToken = "dummy_token_${id}_abcdefghijklmnop",
        tokenHash = TokenParser.sha256("dummy_token_$id"),
        maskedToken = "dummy_••••mnop",
        enabled = enabled,
        status = status,
        expiresAtMs = expiresAtMs
    )
}
