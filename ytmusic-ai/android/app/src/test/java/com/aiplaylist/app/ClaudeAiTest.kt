package com.aiplaylist.app

import com.anthropic.errors.UnauthorizedException
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 실제 Anthropic SDK 로, 가짜 Claude API 서버에 요청을 보내 요청 모양과 답 읽기를 확인한다. */
class ClaudeAiTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun ai(model: String = ClaudeAi.DEFAULT_MODEL) = ClaudeAi("sk-ant-test", model, server.url("/").toString().trimEnd('/'))

    private fun reply(text: String, stop: String = "end_turn", extra: String = "", container: String? = null) {
        val content = (if (extra.isNotEmpty()) "$extra," else "") +
            JSONObject().put("type", "text").put("text", text).toString()
        val c = container?.let { ""","container":{"id":"$it","expires_at":"2026-12-06T09:00:00Z"}""" } ?: ""
        server.enqueue(
            MockResponse().setHeader("Content-Type", "application/json").setBody(
                """{"id":"msg_1","type":"message","role":"assistant","model":"claude-opus-5-5",
                   "content":[$content],"stop_reason":"$stop","stop_sequence":null,
                   "usage":{"input_tokens":10,"output_tokens":10}$c}""",
            ),
        )
    }

    @Test
    fun makeListAsksForJsonAndReadsSongs() {
        reply("""{"songs":[{"artist":"아이유","title":"밤편지"},{"artist":"","title":"Rain"},{"artist":"아이유","title":"밤편지"}]}""")
        val lines = ai().makeList("비 오는 밤 노래")
        assertEquals(listOf("아이유 - 밤편지", "Rain"), lines)

        val req = server.takeRequest()
        assertEquals("/v1/messages", req.requestUrl!!.encodedPath)
        assertEquals("Bearer sk-ant-test", req.getHeader("Authorization")) // SDK 가 키를 이렇게 보낸다
        assertTrue(req.getHeader("anthropic-beta")!!.contains("server-side-fallback-2026-07-01"))
        val body = JSONObject(req.body.readUtf8())
        assertEquals("claude-opus-5-5", body.getString("model"))
        assertEquals("default", body.getString("fallbacks"))
        val output = body.getJSONObject("output_config")
        assertEquals("low", output.getString("effort"))
        assertEquals("json_schema", output.getJSONObject("format").getString("type"))
        val schema = output.getJSONObject("format").getJSONObject("schema")
        assertTrue(schema.getJSONObject("properties").has("songs"))
        assertFalse(schema.getBoolean("additionalProperties"))
        val content = body.getJSONArray("messages").getJSONObject(0).get("content")
        assertEquals("비 오는 밤 노래", if (content is String) content else (content as JSONArray).getJSONObject(0).getString("text"))
    }

    @Test
    fun pickOriginalsSendsCandidatesAndMapsChoices() {
        reply("""{"results":[{"song":0,"choice":1,"reason":"공식 뮤비"},{"song":1,"choice":7,"reason":"없음"}]}""")
        val songs = listOf(
            AiSong("아이유 - 밤편지", listOf(
                Track("q", "KKKKKKKKKKK", "[TJ노래방] 밤편지", "TJ Karaoke", videoType = "MUSIC_VIDEO_TYPE_UGC"),
                Track("q", "MMMMMMMMMMM", "[MV] 밤편지", "이지금 [IU Official]", videoType = "MUSIC_VIDEO_TYPE_OMV"),
            )),
            AiSong("성시경 - 거리에서", listOf(Track("q", "LLLLLLLLLLL", "거리에서 (Cover)", "누군가"))),
        )
        val picks = ai("claude-haiku-5-5").pickOriginals(songs)
        assertEquals(mapOf(0 to 1, 1 to -1), picks) // 범위를 벗어난 번호는 '원곡 없음'

        val req = server.takeRequest()
        assertNull(req.getHeader("anthropic-beta")) // Haiku 에는 거절 대비 기능이 없어 보내지 않음
        val body = JSONObject(req.body.readUtf8())
        assertFalse(body.has("fallbacks"))
        assertEquals("medium", body.getJSONObject("output_config").getString("effort"))
        val sent = body.toString()
        assertTrue(sent.contains("official_video") && sent.contains("이지금 [IU Official]"))
    }

    @Test
    fun findOnWebSearchesYoutubeAndResumesPausedTurn() {
        reply(
            "찾는 중", stop = "pause_turn", container = "container_1",
            extra = """{"type":"server_tool_use","id":"srvtoolu_1","name":"web_search","input":{"query":"성시경 거리에서 MV"}}""",
        )
        reply("""찾았어요 {"videoId":"WWWWWWWWWWW","title":"[MV] 성시경 - 거리에서","channel":"성시경"}""")
        val hit = ai().findOnWeb("성시경 - 거리에서")
        assertEquals(WebHit("WWWWWWWWWWW", "[MV] 성시경 - 거리에서", "성시경"), hit)

        val first = JSONObject(server.takeRequest().body.readUtf8())
        val tool = first.getJSONArray("tools").getJSONObject(0)
        assertEquals("web_search_20260318", tool.getString("type"))
        assertEquals("youtube.com", tool.getJSONArray("allowed_domains").getString(0))
        val second = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("container_1", second.getString("container"))
        val msgs = second.getJSONArray("messages")
        assertEquals(2, msgs.length()) // 멈춘 답을 그대로 붙여 이어서
        assertEquals("assistant", msgs.getJSONObject(1).getString("role"))
    }

    @Test
    fun findOnWebReturnsNullWhenNotSure() {
        reply("""{"videoId": null}""")
        assertNull(ai().findOnWeb("없는가수 - 없는노래"))
    }

    @Test
    fun wrongKeyIsExplained() {
        server.enqueue(
            MockResponse().setResponseCode(401).setHeader("Content-Type", "application/json")
                .setBody("""{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}"""),
        )
        val e = runCatching { ai().makeList("x") }.exceptionOrNull()
        assertTrue(e is UnauthorizedException)
        assertTrue(ClaudeAi.explain(e!!).startsWith("API 키가 맞지 않아요"))
    }
}
