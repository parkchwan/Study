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
    /** AI 가 원곡으로 확인했으면 "확인", 웹 검색으로 찾았으면 "웹". */
    val ai: String = "",
)

/** 한 곡을 찾은 결과: 고른 곡과, AI 가 다시 볼 후보들. */
data class Lookup(val track: Track, val candidates: List<Track>)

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
/**
 * [hl] 은 결과 표시 언어(휴대폰 언어). [gl] 은 비워 두면 YouTube 가 접속 위치(IP)로 나라를 정한다:
 * 그래야 지금 있는 나라에서 재생이 막힌 곡이 검색 단계에서 걸러진다.
 */
class YtMusic(
    private val http: Http = UrlHttp(),
    private val hl: String = Locale.getDefault().language.ifEmpty { "ko" },
    private val gl: String? = null,
) {
    companion object {
        const val ORIGIN = "https://music.youtube.com"
        const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        const val SONGS = "EgWKAQIIAWoMEA4QChADEAQQCRAF" // 검색 필터: 노래
        const val VIDEOS = "EgWKAQIQAWoMEA4QChADEAQQCRAF" // 검색 필터: 동영상
        const val QUICK_LIMIT = 50
        private const val PER_SEARCH = 10
        private val DURATION = Regex("""^\d{1,2}(:\d{2}){1,2}$""")
        private val VIEWS = Regex("""(조회수|views?$|회$|plays?$)""", RegexOption.IGNORE_CASE)
        private val TYPE_LABELS = setOf("노래", "동영상", "에피소드", "song", "video", "episode")

        // 노래방·MR·커버·1시간 반복 등은 원곡이 아니므로 자동으로는 절대 고르지 않는다.
        // 영문 약어는 앞뒤가 영문자가 아닐 때만 (한글 바로 뒤의 "MR" 도 잡도록 \b 대신 씀). MR·TJ·KY 는 대문자만.
        // 입력이 노래방·MR 을 찾는 것이면 [KARAOKE] 전체를, 그 밖의 낱말은 입력에 든 낱말만 봐준다.
        private val KARAOKE = Regex(
            """노래방|karaoke|가라오케|カラオケ|(?<![a-z])(?-i:TJ|KY|MR)(?![a-z])|금영|엠알|(?<![a-z])inst(?:rumental)?(?![a-z])|""" +
                """반주|남자\s*키|여자\s*키|키\s*변경|\d\s*key(?![a-z])|멜로디\s*제거|보컬\s*제거""",
            RegexOption.IGNORE_CASE,
        )
        private val NOT_ORIGINAL = Regex(
            """커버|(?<![a-z])cover(?![a-z])|reaction|리액션|\d+\s*시간|\d+\s*hours?(?![a-z])|(?<![a-z])loop(?![a-z])|""" +
                """반복\s*재생|티저|teaser|sped\s*up|slowed|nightcore|(?<![a-z0-9])8d(?![a-z])|강좌|tutorial|lesson|악보|""" +
                """piano\s*ver|피아노\s*(?:버전|커버|연주)""",
            RegexOption.IGNORE_CASE,
        )
        // 라이브·무대·리믹스는 원곡보다 덜 좋지만, 그것밖에 없으면 고른다.
        private val LESSER = Regex(
            """(?<![a-z])live(?![a-z])|라이브|가요대전|가요제|가요대축제|뮤직뱅크|인기가요|음악중심|엠카운트다운|""" +
                """m\s*countdown|불후의|스케치북|직캠|fancam|교차편집|(?<![a-z])stage(?![a-z])|무대|콘서트|concert|remix|리믹스""",
            RegexOption.IGNORE_CASE,
        )
        private val GOOD = Regex("""official|(?<![a-z])M/?V(?![a-z])|뮤직\s*비디오|(?<![a-z])audio(?![a-z])|topic""", RegexOption.IGNORE_CASE)
        private val TOKEN_SPLIT = Regex("""[\s\-–—~/|,()\[\]]+""")

        private fun hits(re: Regex, query: String, title: String, artist: String): Boolean {
            val q = query.lowercase()
            return re.findAll("$title $artist").any { it.value.lowercase() !in q }
        }

        /** 노래방·MR·커버 같은 원곡이 아닌 영상인지 (입력에 그 낱말이 들어 있으면 아님). */
        fun isUnwanted(query: String, title: String, artist: String): Boolean =
            (!KARAOKE.containsMatchIn(query) && KARAOKE.containsMatchIn("$title $artist")) ||
                hits(NOT_ORIGINAL, query, title, artist)

        fun isUnwanted(t: Track): Boolean = isUnwanted(t.query, t.title, t.artist)

        /** 입력의 낱말(가수·제목)이 결과에 몇 개 들어 있는지. */
        fun matches(query: String, title: String, artist: String): Int {
            val text = "$title $artist".lowercase()
            return TOKEN_SPLIT.split(query.lowercase()).filter { it.length >= 2 }.toSet().count { it in text }
        }

        fun score(query: String, title: String, artist: String, videoType: String): Int {
            var s = 0
            if (isUnwanted(query, title, artist)) s -= 20
            if (hits(LESSER, query, title, artist)) s -= 3
            if (GOOD.containsMatchIn("$title $artist")) s += 2
            s += when (videoType) {
                "MUSIC_VIDEO_TYPE_ATV" -> 4
                "MUSIC_VIDEO_TYPE_OMV" -> 3
                else -> 0
            }
            return s + matches(query, title, artist)
        }

        fun score(t: Track): Int = score(t.query, t.title, t.artist, t.videoType)

        /** 목록에 보여 줄 종류: 음원 / 공식 뮤비 / 영상. */
        fun kind(t: Track): String = when (t.videoType) {
            "MUSIC_VIDEO_TYPE_ATV" -> "음원"
            "MUSIC_VIDEO_TYPE_OMV" -> "공식 뮤비"
            "" -> ""
            else -> "영상"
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
    private val acceptLanguage = if (gl.isNullOrEmpty()) "$hl,en;q=0.5" else "$hl-$gl,$hl;q=0.9"

    private fun clientVersion(): String {
        val f = SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return "1." + f.format(Date()) + ".01.00"
    }

    private fun context(): JSONObject {
        val client = JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", clientVersion()).put("hl", hl)
        gl?.takeIf { it.isNotEmpty() }?.let { client.put("gl", it) }
        visitorData?.takeIf { it.isNotEmpty() }?.let { client.put("visitorData", it) }
        return JSONObject().put("client", client).put("user", JSONObject())
    }

    private fun baseHeaders(cookie: String = "SOCS=CAI"): MutableMap<String, String> {
        val h = mutableMapOf(
            "User-Agent" to UA,
            "Accept" to "*/*",
            "Accept-Language" to acceptLanguage,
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

    private fun searchOrNull(query: String, params: String, errors: MutableList<String>): List<Track> = try {
        search(query, params).take(PER_SEARCH)
    } catch (e: Exception) {
        errors += e.message ?: e.javaClass.simpleName
        emptyList()
    }

    /**
     * 한 곡 찾기. 노래방·MR·커버는 자동으로 고르지 않는다 (그것밖에 없으면 '못 찾음' 으로 두고 [candidates] 로 직접 고르게).
     * 음원(노래)에서 입력과 맞는 곡이 있으면 그것, 아니면 동영상까지 보고 가장 나은 것. 링크로 준 곡은 검색하지 않는다.
     */
    fun find(item: SongItem): Track {
        item.videoId?.let { return describeVideo(item) }
        val errors = mutableListOf<String>()
        val songs = searchOrNull(item.query, SONGS, errors)
        matchingSong(item.query, songs)?.let { return it }
        return choose(item.query, songs, searchOrNull(item.query, VIDEOS, errors), errors)
    }

    /** AI 확인용: 음원·영상을 모두 찾아 후보까지 돌려준다 (후보는 원곡일 것 같은 순서, 최대 12개). */
    fun lookup(item: SongItem): Lookup {
        item.videoId?.let { return Lookup(describeVideo(item), emptyList()) }
        val errors = mutableListOf<String>()
        val songs = searchOrNull(item.query, SONGS, errors)
        val videos = searchOrNull(item.query, VIDEOS, errors)
        return Lookup(choose(item.query, songs, videos, errors), rank(songs + videos).take(12))
    }

    private fun matchingSong(query: String, songs: List<Track>): Track? =
        songs.filterNot { isUnwanted(it) }.maxByOrNull { score(it) }?.takeIf { matches(query, it.title, it.artist) > 0 }

    private fun choose(query: String, songs: List<Track>, videos: List<Track>, errors: List<String>): Track {
        matchingSong(query, songs)?.let { return it }
        val all = songs + videos
        all.filterNot { isUnwanted(it) }.maxByOrNull { score(it) }?.let { return it }
        return when {
            all.isNotEmpty() -> Track(query, note = "원곡을 못 찾음 (노래방·커버만 나옴) · ‘고르기’로 직접 고르세요")
            errors.isNotEmpty() -> Track(query, note = "못 찾음 ${errors.last()}")
            else -> Track(query, note = "못 찾음")
        }
    }

    private fun rank(all: List<Track>): List<Track> =
        all.distinctBy { it.videoId }.sortedWith(compareBy<Track> { isUnwanted(it) }.thenByDescending { score(it) })

    /** ‘바꾸기’ 용 후보: 음원과 영상을 함께, 원곡일 것 같은 순서로. 노래방·커버는 맨 뒤. */
    fun candidates(query: String): List<Track> {
        val errors = mutableListOf<String>()
        val all = searchOrNull(query, SONGS, errors) + searchOrNull(query, VIDEOS, errors)
        if (all.isEmpty() && errors.isNotEmpty()) throw IOException(errors.last())
        return rank(all)
    }

    /**
     * AI 가 웹에서 찾아 온 영상이 실제로 있는지 YouTube 에 물어본다 (oEmbed).
     * 없는 영상·비공개면 null, 확인할 수 없으면(네트워크) AI 가 준 정보 그대로.
     */
    fun verify(query: String, hit: WebHit): Track? {
        val thumb = "https://i.ytimg.com/vi/${hit.videoId}/mqdefault.jpg"
        val fallback = Track(query, hit.videoId, hit.title.ifBlank { query }, hit.channel, thumb = thumb, ai = "웹")
        val r = try {
            val url = "https://www.youtube.com/oembed?format=json&url=" +
                URLEncoder.encode("https://www.youtube.com/watch?v=${hit.videoId}", "UTF-8")
            http.request("GET", url, mapOf("User-Agent" to UA, "Accept-Language" to acceptLanguage))
        } catch (_: IOException) {
            return fallback
        }
        if (r.code in listOf(400, 401, 403, 404)) return null
        val j = runCatching { JSONObject(r.body) }.getOrNull() ?: return fallback
        val t = fallback.copy(title = j.optString("title", fallback.title), artist = j.optString("author_name", hit.channel))
        return if (isUnwanted(t)) null else t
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
                "User-Agent" to UA, "Accept-Language" to acceptLanguage, "Cookie" to "SOCS=CAI; CONSENT=YES+",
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
