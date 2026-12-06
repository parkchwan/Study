package com.aiplaylist.app

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.beta.AnthropicBeta
import com.anthropic.models.beta.messages.BetaJsonOutputFormat
import com.anthropic.models.beta.messages.BetaMessage
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaWebSearchTool20260318
import com.anthropic.models.beta.messages.MessageCreateParams
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.Duration

/** AI 가 웹에서 찾아 온 영상. */
data class WebHit(val videoId: String, val title: String = "", val channel: String = "")

/** 한 곡과 그 검색 후보 (AI 에게 원곡을 고르게 할 때). */
data class AiSong(val query: String, val candidates: List<Track>)

/** 앱이 AI 에게 시키는 일. 화면 테스트에서는 가짜로 바꿔 끼운다. */
interface SongAi {
    /** 요청(예: "비 오는 밤 발라드 20곡")에 맞는 곡 목록을 "가수 - 제목" 줄로. */
    fun makeList(request: String): List<String>

    /** 곡마다 후보 중 원곡의 번호. 원곡이 없으면 -1, 답이 없으면 그 곡은 빠진다. */
    fun pickOriginals(songs: List<AiSong>): Map<Int, Int>

    /** 웹에서 원곡의 공식 YouTube 영상을 찾는다. 못 찾으면 null. */
    fun findOnWeb(query: String): WebHit?
}

/**
 * Claude API 로 [SongAi] 를 한다. 키는 사용자가 넣은 Anthropic API 키 (이 휴대폰에만 저장).
 * [baseUrl] 은 테스트에서 가짜 서버를 쓸 때만.
 */
class ClaudeAi(apiKey: String, private val model: String = DEFAULT_MODEL, baseUrl: String? = null) : SongAi {
    data class ModelOption(val id: String, val label: String)

    companion object {
        const val DEFAULT_MODEL = "claude-opus-5-5"
        val MODELS = listOf(
            ModelOption("claude-opus-5-5", "Opus 5.5 · 가장 정확 (기본)"),
            ModelOption("claude-sonnet-5-5", "Sonnet 5.5 · 요금 절반 정도"),
            ModelOption("claude-haiku-5-5", "Haiku 5.5 · 가장 쌈, 덜 정확"),
        )
        private const val MAX_TOKENS = 16000L
        private const val CHUNK = 10 // 한 번에 확인할 곡 수
        private val JSON_WITH_ID = Regex("""\{[^{}]*"videoId"[^{}]*\}""")
        private val VIDEO_ID_IN_TEXT =Regex("""(?:"videoId"\s*:\s*"|[?&]v=|youtu\.be/|/shorts/)([A-Za-z0-9_-]{11})""")

        private val LIST_SYSTEM = """
            You pick songs for a music app that plays them on YouTube Music.
            Return songs that really exist as studio recordings released by the artist and fit the user's request.
            Write artist and title the way they appear on YouTube Music for a Korean listener: Korean artists in Korean
            (e.g. 아이유, 성시경), other artists by their original name (e.g. Queen, 米津玄師).
            No duplicates. If the request gives no number of songs, return 20. Never return more than 50.
        """.trimIndent()

        private val PICK_SYSTEM = """
            You check search results for a music app. For each requested song you get numbered YouTube Music candidates.
            Pick the candidate that IS the original studio recording of the requested song by its original artist:
            - best: kind "song" (official audio track) by that artist;
            - next: kind "official_video" (official music video) of that song;
            - next: another upload whose audio is clearly the original recording (for example a lyrics video of it).
            Never pick karaoke (노래방, TJ, 금영, KY, MR, 반주, instrumental), covers, live or stage performances, remixes,
            sped up / slowed / 8D versions, loops, reactions, a different song with the same title, or another artist,
            unless the request itself asks for that. If no candidate qualifies, choice is -1.
            reason: at most 8 Korean words.
        """.trimIndent()

        private val WEB_SYSTEM = """
            You find the official YouTube video of a song for a music app.
            Search YouTube for the original studio recording: the official music video on the artist's or label's channel,
            or the official audio on the "<artist> - Topic" channel. Not karaoke, MR, covers, live performances,
            fan-made lyric videos, remixes or loops.
            Use only a video ID that appears in the search results.
            Answer with only JSON: {"videoId": "<11 characters>", "title": "...", "channel": "..."}
            or {"videoId": null} if you are not sure.
        """.trimIndent()

        private fun obj(vararg props: Pair<String, Any>, required: List<String> = props.map { it.first }): Map<String, Any> =
            mapOf("type" to "object", "properties" to mapOf(*props), "required" to required, "additionalProperties" to false)

        private val LIST_SCHEMA = obj(
            "songs" to mapOf("type" to "array", "items" to obj("artist" to mapOf("type" to "string"), "title" to mapOf("type" to "string"))),
        )
        private val PICK_SCHEMA = obj(
            "results" to mapOf(
                "type" to "array",
                "items" to obj(
                    "song" to mapOf("type" to "integer"),
                    "choice" to mapOf("type" to "integer"),
                    "reason" to mapOf("type" to "string"),
                ),
            ),
        )

        /** AI 오류를 사용자가 알아들을 말로. */
        fun explain(e: Throwable): String = when (e) {
            is UnauthorizedException -> "API 키가 맞지 않아요. ⋮ → AI 설정에서 확인해 주세요."
            is PermissionDeniedException -> "이 API 키로는 이 모델을 쓸 수 없어요. AI 설정에서 다른 모델을 골라 보세요."
            is RateLimitException -> "AI 사용 한도에 걸렸어요. 잠시 뒤 다시 해 보세요."
            is AnthropicServiceException -> "AI 오류 (${e.statusCode()}): ${e.message ?: ""}".trim()
            is AnthropicIoException -> "AI 서버에 연결하지 못했어요. 인터넷을 확인해 주세요."
            else -> e.message ?: e.javaClass.simpleName
        }
    }

    private val client: AnthropicClient = AnthropicOkHttpClient.builder()
        .apiKey(apiKey)
        .timeout(Duration.ofMinutes(3))
        .apply { if (baseUrl != null) baseUrl(baseUrl) }
        .build()

    private fun request(
        system: String,
        user: String,
        effort: BetaOutputConfig.Effort,
        schema: Map<String, Any>? = null,
    ): MessageCreateParams.Builder {
        val output = BetaOutputConfig.builder().effort(effort)
        if (schema != null) {
            output.format(
                BetaJsonOutputFormat.builder().schema(
                    BetaJsonOutputFormat.Schema.builder()
                        .putAllAdditionalProperties(schema.mapValues { JsonValue.from(it.value) })
                        .build(),
                ).build(),
            )
        }
        val b = MessageCreateParams.builder()
            .model(model)
            .maxTokens(MAX_TOKENS)
            .system(system)
            .outputConfig(output.build())
            .addUserMessage(user)
        // 드물게 안전 분류기가 거절하면 서버가 다른 모델로 이어서 답하게 (Haiku 는 이 기능이 없음)
        if (!model.startsWith("claude-haiku")) b.addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01).fallbacksDefault()
        return b
    }

    private fun text(m: BetaMessage): String {
        when (m.stopReason().orElse(null)) {
            BetaStopReason.REFUSAL -> throw IOException("AI가 이 요청에 답하지 않았어요")
            BetaStopReason.MAX_TOKENS -> throw IOException("AI 답이 너무 길어 잘렸어요. 곡 수를 줄여 보세요")
            else -> {}
        }
        return m.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString("")
    }

    private fun json(m: BetaMessage): JSONObject {
        val t = text(m)
        return runCatching { JSONObject(t.substring(t.indexOf('{'), t.lastIndexOf('}') + 1)) }
            .getOrElse { throw IOException("AI 답을 읽지 못했어요") }
    }

    override fun makeList(request: String): List<String> {
        val m = client.beta().messages().create(request(LIST_SYSTEM, request, BetaOutputConfig.Effort.LOW, LIST_SCHEMA).build())
        val songs = json(m).optJSONArray("songs") ?: JSONArray()
        return (0 until songs.length()).mapNotNull { i ->
            val s = songs.optJSONObject(i) ?: return@mapNotNull null
            val artist = s.optString("artist").trim()
            val title = s.optString("title").trim()
            when {
                title.isEmpty() -> null
                artist.isEmpty() -> title
                else -> "$artist - $title"
            }
        }.distinct().take(50)
    }

    override fun pickOriginals(songs: List<AiSong>): Map<Int, Int> {
        val out = HashMap<Int, Int>()
        songs.indices.chunked(CHUNK).forEach { idx ->
            val payload = JSONArray()
            idx.forEachIndexed { local, i ->
                val cands = JSONArray()
                songs[i].candidates.forEachIndexed { c, t ->
                    cands.put(
                        JSONObject().put("i", c).put("title", t.title).put("artist", t.artist).put("album", t.album)
                            .put("duration", t.duration).put(
                                "kind",
                                when (t.videoType) {
                                    "MUSIC_VIDEO_TYPE_ATV" -> "song"
                                    "MUSIC_VIDEO_TYPE_OMV" -> "official_video"
                                    else -> "video"
                                },
                            ),
                    )
                }
                payload.put(JSONObject().put("song", local).put("request", songs[i].query).put("candidates", cands))
            }
            val m = client.beta().messages().create(
                request(PICK_SYSTEM, payload.toString(), BetaOutputConfig.Effort.MEDIUM, PICK_SCHEMA).build(),
            )
            val results = json(m).optJSONArray("results") ?: JSONArray()
            for (k in 0 until results.length()) {
                val r = results.optJSONObject(k) ?: continue
                val i = idx.getOrNull(r.optInt("song", -1)) ?: continue
                val choice = r.optInt("choice", -1)
                out[i] = if (choice in songs[i].candidates.indices) choice else -1
            }
        }
        return out
    }

    override fun findOnWeb(query: String): WebHit? {
        var params = request(WEB_SYSTEM, "곡: $query", BetaOutputConfig.Effort.MEDIUM)
            .addTool(BetaWebSearchTool20260318.builder().maxUses(3L).allowedDomains(listOf("youtube.com")).build())
            .build()
        var m = client.beta().messages().create(params)
        var resumes = 0
        while (m.stopReason().orElse(null) == BetaStopReason.PAUSE_TURN && resumes++ < 3) {
            // 서버 쪽 검색이 길어져 잠시 멈춘 것: 받은 답을 그대로 붙여 다시 보내면 이어서 한다
            val b = params.toBuilder().addMessage(m)
            m.container().ifPresent { b.container(it.id()) }
            params = b.build()
            m = client.beta().messages().create(params)
        }
        val t = text(m)
        val j = JSON_WITH_ID.findAll(t).lastOrNull()?.let { runCatching { JSONObject(it.value) }.getOrNull() }
        if (j != null) {
            val id = j.optString("videoId").takeIf { SongParser.VIDEO_ID.matches(it) } ?: return null // {"videoId": null}
            return WebHit(id, j.optString("title"), j.optString("channel"))
        }
        return VIDEO_ID_IN_TEXT.find(t)?.groupValues?.get(1)?.let { WebHit(it) }
    }
}
