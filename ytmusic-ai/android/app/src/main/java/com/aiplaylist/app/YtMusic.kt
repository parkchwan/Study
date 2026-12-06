package com.aiplaylist.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class Track(
    val query: String,
    val videoId: String? = null,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val duration: String = "",
    val thumb: String = "",
    val videoType: String = "",
    val note: String = "",
)

/** 저장 없이 순서대로 재생되는 임시 목록. [musicUrl] 은 YouTube Music, [youtubeUrl] 은 YouTube 용. */
data class QuickList(val musicUrl: String?, val youtubeUrl: String, val count: Int, val truncated: Boolean)

class HttpResponse(val code: Int, val body: String, val location: String?)

interface Http {
    fun request(method: String, url: String, headers: Map<String, String>, body: String? = null): HttpResponse
}

/** 리디렉션을 따라가지 않는 단순 HTTP (임시 목록 주소를 Location 헤더에서 꺼내야 해서). */
class UrlHttp : Http {
    override fun request(method: String, url: String, headers: Map<String, String>, body: String?): HttpResponse {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                c.doOutput = true
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            return HttpResponse(code, text, c.getHeaderField("Location"))
        } finally {
            c.disconnect()
        }
    }
}

class NotLoggedInException : Exception("저장하려면 YouTube Music 로그인이 필요해요")

/**
 * YouTube Music 의 웹 앱이 쓰는 내부 API(InnerTube)를 PC판이 쓰는 ytmusicapi 와 같은 방식으로 부른다.
 * 공식 API 가 아니라서 YouTube 쪽이 바뀌면 고쳐야 할 수 있다.
 */
class YtMusic(private val http: Http = UrlHttp(), private val hl: String = "ko", private val gl: String = "KR") {
    companion object {
        const val ORIGIN = "https://music.youtube.com"
        const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        const val SONGS = "EgWKAQIIAWoMEA4QChADEAQQCRAF" // 검색 필터: 노래
        const val VIDEOS = "EgWKAQIQAWoMEA4QChADEAQQCRAF" // 검색 필터: 동영상
        const val QUICK_LIMIT = 50
        private val DURATION = Regex("""^\d{1,2}(:\d{2}){1,2}$""")
        private val VIEWS = Regex("""(조회수|views?$|회$|plays?$)""", RegexOption.IGNORE_CASE)
        private val TYPE_LABELS = setOf("노래", "동영상", "에피소드", "song", "video", "episode")

        // 노래방·MR·커버·1시간 반복 등은 피하고 공식 음원/뮤비를 고른다. 입력에 그 낱말이 있으면 감점 안 함.
        private val BAD = Regex(
            "노래방|karaoke|\\bMR\\b|\\binst(?:rumental)?\\b|반주|커버|\\bcover\\b|reaction|리액션|" +
                "\\d+\\s*시간|\\d+\\s*hours?\\b|\\bloop\\b|티저|teaser|sped\\s*up|slowed|\\b8d\\b|강좌|" +
                "tutorial|lesson|악보|piano\\s*ver",
            RegexOption.IGNORE_CASE,
        )
        private val GOOD = Regex("official|\\bM/?V\\b|뮤직\\s*비디오|\\baudio\\b|topic", RegexOption.IGNORE_CASE)
        private val TOKEN_SPLIT = Regex("""[\s\-–—~/|,()\[\]]+""")

        fun score(query: String, title: String, artist: String, videoType: String): Int {
            val text = "$title $artist".lowercase()
            val q = query.lowercase()
            var s = 0
            if (BAD.findAll(text).any { it.value.lowercase() !in q }) s -= 5
            if (GOOD.containsMatchIn(text)) s += 2
            s += when (videoType) {
                "MUSIC_VIDEO_TYPE_ATV" -> 3
                "MUSIC_VIDEO_TYPE_OMV" -> 2
                else -> 0
            }
            val tokens = TOKEN_SPLIT.split(q).filter { it.length >= 2 }.toSet()
            return s + tokens.count { it in text }
        }

        /** 검색 응답에서 재생 가능한 곡/영상만 차례대로 꺼낸다. */
        fun parseSearch(json: JSONObject, query: String): List<Track> {
            val renderers = mutableListOf<JSONObject>()
            fun walk(o: Any?) {
                when (o) {
                    is JSONObject -> {
                        val r = o.optJSONObject("musicResponsiveListItemRenderer")
                        if (r != null) renderers += r else o.keys().forEach { walk(o.opt(it)) }
                    }
                    is JSONArray -> for (i in 0 until o.length()) walk(o.opt(i))
                }
            }
            walk(json)
            return renderers.mapNotNull { r -> parseItem(r, query) }
        }

        private fun JSONObject.path(vararg keys: Any): Any? {
            var cur: Any? = this
            for (k in keys) {
                cur = when {
                    cur is JSONObject && k is String -> cur.opt(k)
                    cur is JSONArray && k is Int -> cur.opt(k)
                    else -> return null
                }
            }
            return cur
        }

        private fun runsText(column: JSONObject?): String {
            val runs = column?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                ?.optJSONObject("text")?.optJSONArray("runs") ?: return ""
            return (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text") ?: "" }
        }

        private fun parseItem(r: JSONObject, query: String): Track? {
            if (r.optString("musicItemRendererDisplayPolicy") == "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT") return null
            val watch = r.path(
                "overlay", "musicItemThumbnailOverlayRenderer", "content", "musicPlayButtonRenderer",
                "playNavigationEndpoint", "watchEndpoint",
            ) as? JSONObject
            val cols = r.optJSONArray("flexColumns") ?: return null
            val videoId = watch?.optString("videoId")?.takeIf { it.isNotEmpty() }
                ?: (r.path("playlistItemData", "videoId") as? String)
                ?: (cols.optJSONObject(0)?.path(
                    "musicResponsiveListItemFlexColumnRenderer", "text", "runs", 0,
                    "navigationEndpoint", "watchEndpoint", "videoId",
                ) as? String)
                ?: return null
            if (!SongParser.VIDEO_ID.matches(videoId)) return null
            val videoType = watch?.path(
                "watchEndpointMusicSupportedConfigs", "watchEndpointMusicConfig", "musicVideoType",
            ) as? String ?: ""

            val title = runsText(cols.optJSONObject(0))
            val parts = runsText(cols.optJSONObject(1)).split(" • ").map { it.trim() }.filter { it.isNotEmpty() }
                .let { p -> if (p.size >= 2 && p[0].lowercase() in TYPE_LABELS) p.drop(1) else p }
            val duration = parts.lastOrNull { DURATION.matches(it) } ?: ""
            val artist = parts.firstOrNull()?.takeUnless { DURATION.matches(it) || VIEWS.containsMatchIn(it) } ?: ""
            val album = if (videoType == "MUSIC_VIDEO_TYPE_ATV") {
                parts.getOrNull(1)?.takeUnless { DURATION.matches(it) || VIEWS.containsMatchIn(it) } ?: ""
            } else ""
            val thumbs = r.path("thumbnail", "musicThumbnailRenderer", "thumbnail", "thumbnails") as? JSONArray
            var thumb = ""
            if (thumbs != null) {
                for (i in 0 until thumbs.length()) {
                    val t = thumbs.optJSONObject(i) ?: continue
                    thumb = t.optString("url")
                    if (t.optInt("width") >= 100) break
                }
            }
            return Track(query, videoId, title, artist, album, duration, thumb, videoType)
        }

        private fun sha1Hex(s: String): String =
            MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

        fun cookieValue(cookie: String, name: String): String? = cookie.split(";")
            .map { it.trim() }.firstOrNull { it.startsWith("$name=") }?.substringAfter("=")

        /** 로그인 쿠키로 YouTube 내부 API 를 부를 때 쓰는 서명 (ytmusicapi 와 같음). */
        fun sapisidHash(sapisid: String, nowSeconds: Long): String =
            "SAPISIDHASH ${nowSeconds}_" + sha1Hex("$nowSeconds $sapisid $ORIGIN")

        fun hasLogin(cookie: String?): Boolean =
            cookie != null && (cookieValue(cookie, "__Secure-3PAPISID") ?: cookieValue(cookie, "SAPISID")) != null
    }

    @Volatile private var visitorData: String? = null

    private fun clientVersion(): String {
        val f = SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return "1." + f.format(Date()) + ".01.00"
    }

    private fun context(): JSONObject {
        val client = JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", clientVersion())
            .put("hl", hl).put("gl", gl)
        visitorData?.takeIf { it.isNotEmpty() }?.let { client.put("visitorData", it) }
        return JSONObject().put("client", client).put("user", JSONObject())
    }

    private fun baseHeaders(cookie: String = "SOCS=CAI"): MutableMap<String, String> {
        val h = mutableMapOf(
            "User-Agent" to UA,
            "Accept" to "*/*",
            "Accept-Language" to "$hl-$gl,$hl;q=0.9",
            "Content-Type" to "application/json",
            "Origin" to ORIGIN,
            "Referer" to "$ORIGIN/",
            "Cookie" to cookie,
        )
        visitorData?.takeIf { it.isNotEmpty() }?.let { h["X-Goog-Visitor-Id"] = it }
        return h
    }

    /** ytmusicapi 처럼 첫 요청 전에 방문자 ID 를 받아 둔다 (없어도 동작은 함). */
    private fun ensureVisitor() {
        if (visitorData != null) return
        try {
            val r = http.request("GET", "$ORIGIN/", mapOf("User-Agent" to UA, "Cookie" to "SOCS=CAI"))
            visitorData = Regex("\"VISITOR_DATA\":\"([^\"]+)\"").find(r.body)?.groupValues?.get(1) ?: ""
        } catch (_: IOException) {
        }
    }

    private fun post(endpoint: String, body: JSONObject, headers: Map<String, String>): JSONObject {
        body.put("context", context())
        val r = http.request("POST", "$ORIGIN/youtubei/v1/$endpoint?prettyPrint=false", headers, body.toString())
        if (r.code !in 200..299) {
            val msg = runCatching { JSONObject(r.body).getJSONObject("error").getString("message") }.getOrNull()
            throw IOException("YouTube Music 응답 ${r.code}" + (msg?.let { ": $it" } ?: ""))
        }
        return JSONObject(r.body)
    }

    fun search(query: String, params: String): List<Track> {
        ensureVisitor()
        val body = JSONObject().put("query", query).put("params", params)
        return parseSearch(post("search", body, baseHeaders()), query)
    }

    /** 한 곡 찾기: 음원(노래)에서 먼저, 엉뚱하거나 없으면 동영상에서. 링크로 준 곡은 검색하지 않는다. */
    fun find(item: SongItem): Track {
        item.videoId?.let { return describeVideo(item) }
        var best: Pair<Int, Track>? = null
        var lastError = ""
        for ((params, note) in listOf(SONGS to "", VIDEOS to "음원이 없어 영상으로 찾음")) {
            val results = try {
                search(item.query, params).take(5)
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
                continue
            }
            for (t in results) {
                val s = score(item.query, t.title, t.artist, t.videoType)
                if (best == null || s > best.first) best = s to t.copy(note = note)
            }
            if (best != null && best.first >= 0) break
        }
        return best?.second ?: Track(item.query, note = "못 찾음 $lastError".trim())
    }

    private fun describeVideo(item: SongItem): Track {
        val id = item.videoId!!
        return try {
            val url = "https://www.youtube.com/oembed?format=json&url=" +
                URLEncoder.encode("https://www.youtube.com/watch?v=$id", "UTF-8")
            val j = JSONObject(http.request("GET", url, mapOf("User-Agent" to UA)).body)
            Track(item.query, id, j.optString("title", id), j.optString("author_name"),
                thumb = "https://i.ytimg.com/vi/$id/default.jpg")
        } catch (_: Exception) {
            Track(item.query, id, "링크로 넣은 곡", thumb = "https://i.ytimg.com/vi/$id/default.jpg")
        }
    }

    /**
     * 저장 없이 순서대로 재생되는 임시 목록 (처음 50곡).
     * youtube.com/watch_videos 가 넘겨 주는 임시 재생목록 ID(TLGG…)를 music.youtube.com 주소에 붙인다.
     */
    fun quickList(videoIds: List<String>): QuickList {
        val ids = videoIds.filter { SongParser.VIDEO_ID.matches(it) }.take(QUICK_LIMIT)
        require(ids.isNotEmpty()) { "재생할 곡이 없어요" }
        val raw = "https://www.youtube.com/watch_videos?video_ids=" + ids.joinToString("%2C")
        val truncated = videoIds.size > QUICK_LIMIT
        try {
            val r = http.request("GET", raw, mapOf(
                "User-Agent" to UA, "Accept-Language" to "$hl-$gl,$hl;q=0.9", "Cookie" to "SOCS=CAI; CONSENT=YES+",
            ))
            val loc = r.location ?: ""
            val list = Regex("[?&]list=([A-Za-z0-9_-]+)").find(loc)?.groupValues?.get(1)
            if (list != null) {
                val v = Regex("[?&]v=([A-Za-z0-9_-]{11})").find(loc)?.groupValues?.get(1) ?: ids[0]
                return QuickList(
                    "https://music.youtube.com/watch?v=$v&list=$list",
                    "https://www.youtube.com/watch?v=$v&list=$list", ids.size, truncated,
                )
            }
        } catch (_: IOException) {
        }
        return QuickList(null, raw, ids.size, truncated) // 임시 목록 ID 를 못 받아도 이 주소는 YouTube 에서 동작
    }

    /** 원할 때만: 내 YouTube Music 보관함에 비공개 재생목록으로 저장하고 재생목록 ID 를 돌려준다. */
    fun createPlaylist(title: String, videoIds: List<String>, cookie: String?, nowSeconds: Long): String {
        val sapisid = cookie?.let { cookieValue(it, "__Secure-3PAPISID") ?: cookieValue(it, "SAPISID") }
            ?: throw NotLoggedInException()
        val ids = videoIds.filter { SongParser.VIDEO_ID.matches(it) }.distinct()
        require(ids.isNotEmpty()) { "저장할 곡이 없어요" }
        ensureVisitor()
        val headers = baseHeaders(cookie).apply {
            put("Authorization", sapisidHash(sapisid, nowSeconds))
            put("X-Goog-AuthUser", "0")
            put("X-Origin", ORIGIN)
        }
        val body = JSONObject()
            .put("title", title.replace(Regex("[<>]"), "").trim().take(150))
            .put("description", "AI 추천 목록 (AI 추천곡 재생 앱으로 만듦)")
            .put("privacyStatus", "PRIVATE")
            .put("videoIds", JSONArray(ids))
        val r = try {
            post("playlist/create", body, headers)
        } catch (e: IOException) {
            if (e.message?.contains(" 401") == true || e.message?.contains(" 403") == true) throw NotLoggedInException()
            throw e
        }
        return r.optString("playlistId").ifEmpty { throw IOException("저장이 거절됐어요: ${r.toString().take(200)}") }
    }
}
