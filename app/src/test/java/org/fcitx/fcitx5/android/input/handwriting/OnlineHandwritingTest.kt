/* SPDX-License-Identifier: GPL-3.0-only */
package org.fcitx.fcitx5.android.input.handwriting

import org.junit.Assert.assertEquals
import org.junit.Test
import org.json.JSONObject

class OnlineHandwritingTest {
    @Test
    fun usesFastModeOnlyForOfficialDeepSeekFlash() {
        val official = OnlineHandwriting.chatEndpoint("https://api.deepseek.com")
        val gateway = OnlineHandwriting.chatEndpoint("https://example.com/v1")
        val hints = listOf("藏", "藏", "invalid", "臧")
        val request = OnlineHandwriting.recognitionRequest("deepseek-flash", official, "test", 13, hints)
        assertEquals("disabled", request.getJSONObject("thinking").getString("type"))
        val content = request.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        val text = content.getJSONObject(0).getString("text")
        assertEquals(true, text.contains("13 pen strokes") && text.contains("藏、臧") && !text.contains("invalid"))
        val generic = OnlineHandwriting.recognitionRequest("deepseek-flash", gateway, "test", 13, hints)
        assertEquals(false, generic.has("thinking"))
        assertEquals(false, generic.has("max_tokens"))
    }

    @Test
    fun acceptsCandidatesInAFencedJsonArray() {
        val fence = Char(96).toString().repeat(3)
        val response = fence + "json\n[\"藏\", \"臧\", \"藏\", \"不确定\", 1]\n" + fence
        assertEquals(listOf("藏", "臧"), OnlineHandwriting.parseCandidates(response))
    }

    @Test
    fun migratesSingleProviderAndPreservesSelectionAcrossSave() {
        val legacy = JSONObject("""{"endpoint":"https://api.deepseek.com/chat/completions","model":"deepseek-flash","key":"test-key"}""")
        val migrated = OnlineHandwriting.decodeProviders(legacy)
        assertEquals(0, migrated.active)
        assertEquals("api.deepseek.com", migrated.entries.single().name)
        val second = OnlineHandwriting.Provider("OpenAI", OnlineHandwriting.Config(
            OnlineHandwriting.DEFAULT_ENDPOINT, OnlineHandwriting.DEFAULT_MODEL, "second-key"))
        for (active in listOf(-1, 0, 1)) {
            val providers = OnlineHandwriting.Providers(migrated.entries + second, active)
            assertEquals(providers, OnlineHandwriting.decodeProviders(OnlineHandwriting.encodeProviders(providers)))
        }
    }

    @Test
    fun modelEndpointPreservesProviderPrefixAndQuery() {
        assertEquals("https://api.deepseek.com/models",
            OnlineHandwriting.modelsEndpoint("https://api.deepseek.com/chat/completions").toString())
        assertEquals("https://gateway.example/openai/v1/models?project=abc%2Fdef",
            OnlineHandwriting.modelsEndpoint("https://gateway.example/openai/v1/chat/completions/?project=abc%2Fdef").toString())
    }

    @Test
    fun baseAndFullAddressesResolveToTheSameProviderRoutes() {
        val base = "https://developer.amd.com.cn/radeon/api/v1"
        val query = "?project=abc%2Fdef"
        for (path in listOf("", "/", "/chat/completions", "/models")) {
            val address = base + path + query
            assertEquals("$base/models$query", OnlineHandwriting.modelsEndpoint(address).toString())
            assertEquals("$base/chat/completions$query", OnlineHandwriting.chatEndpoint(address).toString())
        }
        assertEquals("https://api.deepseek.com/chat/completions",
            OnlineHandwriting.chatEndpoint("https://api.deepseek.com").toString())
    }

    @Test
    fun modelListSkipsMissingIdsAndDeduplicates() {
        val payload = JSONObject("""{"data":[{"id":"b"},{},{"id":"a"},{"id":"a"},{"id":null}]}""")
        assertEquals(listOf("a", "b"), OnlineHandwriting.parseModels(payload))
    }

    @Test
    fun modelOutputKeepsOnlyUniqueSingleHanCharacters() {
        val response = "謝\n谢\n𠮷\n謝\n不知道\nA\n一\n二\n三"
        assertEquals(listOf("謝", "谢", "𠮷", "一", "二"), OnlineHandwriting.parseCandidates(response))
    }

    @Test
    fun modelOutputAcceptsNumberedAndSeparatedCandidates() {
        val response = "候选字\n1. 藏\n2、臧\n- 葬、𠮷，藏\n可能是 藏"
        assertEquals(listOf("藏", "臧", "葬", "𠮷"), OnlineHandwriting.parseCandidates(response))
    }

    @Test
    fun personalMatchWrapsDirectionAndRequiresSameStrokeCount() {
        val sample = byteArrayOf(1, -1, 100, 60, 60)
        assertEquals(0.5, PersonalHandwriting.distance(sample, byteArrayOf(1, 1, 100, 60, 60)), 0.0)
        assertEquals(Double.POSITIVE_INFINITY, PersonalHandwriting.distance(sample, byteArrayOf(2, -1, 100, 60, 60)), 0.0)
    }
}
