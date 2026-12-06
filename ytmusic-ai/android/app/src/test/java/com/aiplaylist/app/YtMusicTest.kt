package com.aiplaylist.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.Locale

class YtMusicTest {
    private fun item(
        videoId: String?,
        title: String,
        subtitleRuns: List<String>,
        type: String = "MUSIC_VIDEO_TYPE_ATV",
        greyOut: Boolean = false,
    ): String {
        val runs = subtitleRuns.flatMapIndexed { i, t -> if (i == 0) listOf(t) else listOf(" • ", t) }
            .joinToString(",") { JSONObject().put("text", it).toString() }
        val overlay = if (videoId == null) "" else """
            "overlay":{"musicItemThumbnailOverlayRenderer":{"content":{"musicPlayButtonRenderer":{"playNavigationEndpoint":
              {"watchEndpoint":{"videoId":"$videoId","watchEndpointMusicSupportedConfigs":
                {"watchEndpointMusicConfig":{"musicVideoType":"$type"}}}}}}}},"""
        val policy = if (greyOut) "\"musicItemRendererDisplayPolicy\":\"MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT\"," else ""
        return """{"musicResponsiveListItemRenderer":{$overlay $policy
            "thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[
              {"url":"https://img/60","width":60,"height":60},{"url":"https://img/120","width":120,"height":120}]}}},
            "flexColumns":[
              {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$title"}]}}},
              {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[$runs]}}}]}}"""
    }

    private fun response(vararg items: String) = JSONObject(
        """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":
           {"contents":[{"musicShelfRenderer":{"contents":[${items.joinToString(",")}]}}]}}}}]}}}""",
    )

    @Test
    fun parsesSongsVideosAndSkipsUnplayable() {
        val json = response(
            item("BzYnNdJhZQw", "밤편지", listOf("아이유", "Palette", "4:13")),
            item("OOOOOOOOOOO", "밤편지 MV", listOf("동영상", "이지금 [IU Official]", "조회수 3.1억회", "4:30"),
                type = "MUSIC_VIDEO_TYPE_OMV"),
            item("GGGGGGGGGGG", "회색 처리된 곡", listOf("누군가", "1:00"), greyOut = true),
            item(null, "아이유", listOf("아티스트", "구독자 1000만명")),
        )
        val tracks = YtMusic.parseSearch(json, "아이유 - 밤편지")
        assertEquals(2, tracks.size)
        val song = tracks[0]
        assertEquals("BzYnNdJhZQw", song.videoId)
        assertEquals("밤편지", song.title)
        assertEquals("아이유", song.artist)
        assertEquals("Palette", song.album)
        assertEquals("4:13", song.duration)
        assertEquals("https://img/120", song.thumb)
        val video = tracks[1]
        assertEquals("이지금 [IU Official]", video.artist) // "동영상" 종류 표시는 건너뜀
        assertEquals("", video.album)
        assertEquals("4:30", video.duration)
        assertEquals("MUSIC_VIDEO_TYPE_OMV", video.videoType)
    }

    @Test
    fun scoringAvoidsKaraokeButRespectsTheQuery() {
        val q = "성시경 - 거리에서"
        val karaoke = YtMusic.score(q, "[노래방] 성시경 - 거리에서 MR (남-2key)", "하다지 MR", "MUSIC_VIDEO_TYPE_UGC")
        val lyrics = YtMusic.score(q, "성시경 - 거리에서 [가사/Lyrics]", "웅키", "MUSIC_VIDEO_TYPE_UGC")
        val official = YtMusic.score(q, "거리에서", "성시경", "MUSIC_VIDEO_TYPE_ATV")
        assertTrue(karaoke < 0)
        assertTrue(official > lyrics && lyrics > karaoke)
        assertTrue(YtMusic.score("The Killers - Mr. Brightside", "Mr. Brightside", "The Killers", "") > 0)
        assertTrue(YtMusic.score("선미 - 24시간이 모자라", "24시간이 모자라", "선미", "") > 0)
        assertTrue(YtMusic.score("선미 - 보름달", "보름달 1시간 반복", "x", "") < 0)
    }

    private class FakeHttp(val handler: (String, String, Map<String, String>, String?) -> HttpResponse) : Http {
        val calls = mutableListOf<Triple<String, Map<String, String>, String?>>()
        override fun request(method: String, url: String, headers: Map<String, String>, body: String?): HttpResponse {
            calls += Triple(url, headers, body)
            return handler(method, url, headers, body)
        }
    }

    @Test
    fun findFallsBackToVideosWhenSongSearchIsEmptyAndPicksBest() {
        val songsEmpty = """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[]}}}"""
        val videos = response(
            item("KKKKKKKKKKK", "[노래방] 성시경 - 거리에서 MR", listOf("하다지 MR", "조회수 2만회", "4:40"), "MUSIC_VIDEO_TYPE_UGC"),
            item("LLLLLLLLLLL", "성시경 - 거리에서 [가사]", listOf("웅키", "조회수 9만회", "4:41"), "MUSIC_VIDEO_TYPE_UGC"),
        ).toString()
        val http = FakeHttp { method, url, _, body ->
            when {
                method == "GET" -> HttpResponse(200, "<script>ytcfg.set({\"VISITOR_DATA\":\"VD123\"});</script>", null)
                url.contains("/search") && body!!.contains(YtMusic.SONGS) -> HttpResponse(200, songsEmpty, null)
                else -> HttpResponse(200, videos, null)
            }
        }
        val t = YtMusic(http).find(SongItem("성시경 - 거리에서"))
        assertEquals("LLLLLLLLLLL", t.videoId)
        assertEquals("영상", YtMusic.kind(t))
        val searchCall = http.calls.first { it.first.contains("/search") }
        assertEquals("VD123", searchCall.second["X-Goog-Visitor-Id"])
        val ctx = JSONObject(searchCall.third!!).getJSONObject("context").getJSONObject("client")
        assertEquals("WEB_REMIX", ctx.getString("clientName"))
        // 나라는 고정하지 않는다: YouTube 가 접속 위치로 정해야 그 나라에서 막힌 곡이 걸러진다
        assertFalse(ctx.has("gl"))
        assertEquals(Locale.getDefault().language.ifEmpty { "ko" }, ctx.getString("hl"))
    }

    private fun searchHttp(songs: List<String>, videos: List<String>) = FakeHttp { method, url, _, body ->
        when {
            method == "GET" -> HttpResponse(200, "", null)
            url.contains("/search") && body!!.contains(YtMusic.SONGS) -> HttpResponse(200, response(*songs.toTypedArray()).toString(), null)
            else -> HttpResponse(200, response(*videos.toTypedArray()).toString(), null)
        }
    }

    @Test
    fun neverPicksKaraokeEvenWhenItIsListedAsASong() {
        // 실제로 겪은 경우: 노래방(TJ) 반주가 골라져 원곡 대신 나왔다
        val http = searchHttp(
            songs = listOf(item("TTTTTTTTTTT", "[TJ노래방 / MR Live] 밤편지 - IU", listOf("TJ Karaoke", "4:20"))),
            videos = listOf(
                item("KKKKKKKKKKK", "[TJ노래방] 밤편지 - 아이유(IU) / TJ Karaoke", listOf("TJ KARAOKE", "4:20"), "MUSIC_VIDEO_TYPE_UGC"),
                item("SSSSSSSSSSS", "아이유(IU) - 밤편지♬ | 2017 SBS 가요대전", listOf("SBS", "4:30"), "MUSIC_VIDEO_TYPE_UGC"),
                item("LLLLLLLLLLL", "아이유(IU) - 밤편지 [가사/Lyrics]", listOf("웅키", "4:14"), "MUSIC_VIDEO_TYPE_UGC"),
            ),
        )
        val t = YtMusic(http).find(SongItem("아이유 - 밤편지"))
        assertEquals("LLLLLLLLLLL", t.videoId) // 원곡 소리인 가사 영상 > 무대 영상, 노래방은 제외
    }

    @Test
    fun onlyKaraokeFoundMeansNotFoundInsteadOfPlayingIt() {
        val http = searchHttp(
            songs = emptyList(),
            videos = listOf(item("KKKKKKKKKKK", "[금영노래방] 거리에서 - 성시경 / KY Karaoke", listOf("KY", "4:20"), "MUSIC_VIDEO_TYPE_UGC")),
        )
        val t = YtMusic(http).find(SongItem("성시경 - 거리에서"))
        assertNull(t.videoId)
        assertTrue(t.note.startsWith("원곡을 못 찾음"))
    }

    @Test
    fun karaokeWordsInTheQueryAreAllowed() {
        assertFalse(YtMusic.isUnwanted("아이유 밤편지 MR", "[TJ노래방] 밤편지 MR", "TJ"))
        assertTrue(YtMusic.isUnwanted("아이유 - 밤편지", "밤편지MR", "누군가")) // 한글 바로 뒤의 MR 도
        assertFalse(YtMusic.isUnwanted("Mr.Children - Tomorrow never knows", "Tomorrow never knows", "Mr.Children"))
        assertFalse(YtMusic.isUnwanted("미스터칠드런 - Tomorrow never knows", "Tomorrow never knows", "Mr.Children"))
    }

    @Test
    fun locationIsUsedOnlyWhenGiven() {
        val http = searchHttp(listOf(item("BzYnNdJhZQw", "밤편지", listOf("아이유", "4:13"))), emptyList())
        YtMusic(http, "ko", "KR").find(SongItem("아이유 - 밤편지"))
        val ctx = JSONObject(http.calls.first { it.first.contains("/search") }.third!!)
            .getJSONObject("context").getJSONObject("client")
        assertEquals("KR", ctx.getString("gl"))
        assertEquals(1, http.calls.count { it.first.contains("/search") }) // 맞는 음원이 있으면 영상 검색은 안 함
    }

    @Test
    fun candidatesPutOriginalsFirstAndKaraokeLast() {
        val http = searchHttp(
            songs = listOf(item("BzYnNdJhZQw", "밤편지", listOf("아이유", "Palette", "4:13"))),
            videos = listOf(
                item("KKKKKKKKKKK", "[TJ노래방 / MR Live] 밤편지 - IU", listOf("TJ Karaoke", "4:20"), "MUSIC_VIDEO_TYPE_UGC"),
                item("MMMMMMMMMMM", "[MV] IU(아이유) _ Through the Night(밤편지)", listOf("이지금 [IU Official]", "4:54"), "MUSIC_VIDEO_TYPE_OMV"),
                item("BzYnNdJhZQw", "밤편지", listOf("아이유", "4:13")),
            ),
        )
        val c = YtMusic(http).candidates("아이유 - 밤편지")
        assertEquals(listOf("MMMMMMMMMMM", "BzYnNdJhZQw", "KKKKKKKKKKK"), c.map { it.videoId })
        assertEquals(listOf("공식 뮤비", "음원", "영상"), c.map { YtMusic.kind(it) })
        assertTrue(YtMusic.isUnwanted(c.last()))
    }

    @Test
    fun quickListUsesTemporaryPlaylistFromRedirect() {
        val http = FakeHttp { _, url, _, _ ->
            assertTrue(url.startsWith("https://www.youtube.com/watch_videos?video_ids=AAAAAAAAAAA%2CBBBBBBBBBBB"))
            HttpResponse(303, "", "https://www.youtube.com/watch?v=AAAAAAAAAAA&list=TLGGabc123")
        }
        val q = YtMusic(http).quickList(listOf("AAAAAAAAAAA", "BBBBBBBBBBB", "bad"))
        assertEquals("https://music.youtube.com/watch?v=AAAAAAAAAAA&list=TLGGabc123", q.musicUrl)
        assertEquals(2, q.count)
    }

    @Test
    fun quickListFallsBackWhenBlocked() {
        val http = FakeHttp { _, _, _, _ -> HttpResponse(302, "", "https://www.google.com/sorry/index?continue=x") }
        val ids = (0 until 60).map { "%011d".format(it) }
        val q = YtMusic(http).quickList(ids)
        assertNull(q.musicUrl)
        assertTrue(q.youtubeUrl.startsWith("https://www.youtube.com/watch_videos?video_ids="))
        assertEquals(50, q.count)
        assertTrue(q.truncated)
    }

    @Test
    fun createPlaylistSignsWithSapisidHashAndOnlyWhenLoggedIn() {
        val http = FakeHttp { method, _, _, _ ->
            if (method == "GET") HttpResponse(200, "", null) else HttpResponse(200, """{"playlistId":"PLxyz"}""", null)
        }
        val yt = YtMusic(http)
        try {
            yt.createPlaylist("t", listOf("AAAAAAAAAAA"), "PREF=1", 1L)
            throw AssertionError("로그인 없이 저장되면 안 됨")
        } catch (_: NotLoggedInException) {
        }
        val cookie = "PREF=1; __Secure-3PAPISID=abc/DEF; SID=z"
        val id = yt.createPlaylist("<비> 오는 밤", listOf("AAAAAAAAAAA", "AAAAAAAAAAA", "BBBBBBBBBBB"), cookie, 1700000000L)
        assertEquals("PLxyz", id)
        val (url, headers, body) = http.calls.last()
        assertTrue(url.startsWith("https://music.youtube.com/youtubei/v1/playlist/create"))
        val expected = MessageDigest.getInstance("SHA-1").digest("1700000000 abc/DEF https://music.youtube.com".toByteArray())
            .joinToString("") { "%02x".format(it) }
        assertEquals("SAPISIDHASH 1700000000_$expected", headers["Authorization"])
        assertEquals(cookie, headers["Cookie"])
        val j = JSONObject(body!!)
        assertEquals("비 오는 밤", j.getString("title"))
        assertEquals("PRIVATE", j.getString("privacyStatus"))
        assertEquals(2, j.getJSONArray("videoIds").length())
    }
}
