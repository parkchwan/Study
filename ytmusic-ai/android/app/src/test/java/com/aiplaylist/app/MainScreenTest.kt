package com.aiplaylist.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 실제 화면(MainActivity)을 가짜 네트워크로 띄워 본다: 공유받기 → 찾기 → 재생 → 빼기 → 저장(로그인 요구).
 * 기기·에뮬레이터 없이 JVM 에서 돈다. 화면 사진은 app/build/screens/ 에 남는다.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class MainScreenTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val songs = mapOf(
        "아이유 - 밤편지" to Triple("BzYnNdJhZQw", "밤편지", "아이유"),
        "성시경 - 거리에서" to Triple("CCCCCCCCCCC", "거리에서", "성시경"),
        "Rain by 태연" to Triple("DDDDDDDDDDD", "Rain", "태연"),
    )

    private val answer = """
        비 오는 밤 추천곡이에요! 🎧

        1. **아이유 - 밤편지**: 잔잔해요.
        2. 성시경 – 거리에서
        3. "Rain" by 태연 — 피아노가 좋은 곡
        4. 없는가수 - 없는노래

        즐감하세요
    """.trimIndent()

    // 동영상 검색에서만 나오는 것: 노래방 반주와 공식 뮤비
    private val videos = mapOf(
        "아이유 - 밤편지" to listOf(
            listOf("KKKKKKKKKKK", "[TJ노래방 / MR Live] 밤편지 - IU", "TJ Karaoke", "MUSIC_VIDEO_TYPE_UGC"),
            listOf("MMMMMMMMMMM", "[MV] IU(아이유) _ Through the Night(밤편지)", "이지금 [IU Official]", "MUSIC_VIDEO_TYPE_OMV"),
        ),
    )

    private fun itemJson(id: String, title: String, artist: String, type: String) = """{"musicResponsiveListItemRenderer":{
            "overlay":{"musicItemThumbnailOverlayRenderer":{"content":{"musicPlayButtonRenderer":{"playNavigationEndpoint":
              {"watchEndpoint":{"videoId":"$id","watchEndpointMusicSupportedConfigs":
                {"watchEndpointMusicConfig":{"musicVideoType":"$type"}}}}}}}},
            "flexColumns":[
              {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$title"}]}}},
              {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$artist"},{"text":" • "},{"text":"3:30"}]}}}]}}"""

    private fun searchJson(query: String, params: String): String {
        val items = if (params == YtMusic.SONGS) {
            listOfNotNull(songs[query]?.let { (id, title, artist) -> itemJson(id, title, artist, "MUSIC_VIDEO_TYPE_ATV") })
        } else {
            videos[query].orEmpty().map { (id, title, artist, type) -> itemJson(id, title, artist, type) }
        }
        if (items.isEmpty()) return """{"contents":{}}"""
        return """{"contents":{"sectionListRenderer":{"contents":[{"musicShelfRenderer":{"contents":[${items.joinToString(",")}]}}]}}}"""
    }

    private val fakeHttp = object : Http {
        override fun request(method: String, url: String, headers: Map<String, String>, body: String?) = when {
            url.contains("/oembed") ->
                HttpResponse(200, """{"title":"[MV] 성시경 - 거리에서","author_name":"성시경 Official"}""", null)
            url.contains("watch_videos") ->
                HttpResponse(303, "", "https://www.youtube.com/watch?v=BzYnNdJhZQw&list=TLGGtest123")
            url.contains("/search") -> JSONObject(body!!).let {
                HttpResponse(200, searchJson(it.getString("query"), it.getString("params")), null)
            }
            else -> HttpResponse(200, "", null)
        }
    }

    @Before
    fun setUp() {
        AppViewModel.httpForTests = fakeHttp
        ApplicationProvider.getApplicationContext<android.app.Application>()
            .getSharedPreferences("app", 0).edit().clear().commit()
    }

    @After
    fun tearDown() {
        AppViewModel.httpForTests = null
        AppViewModel.aiForTests = null
    }

    /** 화면 사진 (확인용, 실패해도 테스트는 계속). */
    private fun ActivityScenario<MainActivity>.screenshot(name: String) {
        compose.waitForIdle()
        runCatching {
            onActivity { activity ->
                val v = activity.window.decorView
                val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
                v.draw(Canvas(bmp))
                val dir = File("build/screens").apply { mkdirs() }
                File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }.onFailure { println("screenshot $name failed: $it") }
    }

    /** 아래쪽 알림(스낵바)이 버튼을 가리지 않게 사라질 때까지 기다린다. */
    private fun waitForSnackbarGone() =
        compose.waitUntil(15_000) { compose.onAllNodesWithText("찾았어요", substring = true).fetchSemanticsNodes().isEmpty() }

    private fun waitForText(text: String, substring: Boolean = false) =
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun shareFromAiAppFindsSongsInOrderAndOpensYouTubeMusic() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val share = Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_SEND)
            .setType("text/plain").putExtra(Intent.EXTRA_TEXT, answer)
        ActivityScenario.launch<MainActivity>(share).use { scenario ->
            waitForText("YouTube Music에서 재생 ▶")
            scenario.screenshot("1-results")
            compose.onNodeWithText("3곡 · 못 찾음 1", substring = true).assertExists()
            listOf("밤편지", "거리에서", "Rain").forEach {
                compose.onNodeWithTag("list").performScrollToNode(hasText(it))
                compose.onNodeWithText(it).assertExists()
            }
            compose.onNodeWithTag("list").performScrollToNode(hasText("없는가수 - 없는노래"))
            compose.onNodeWithText("못 찾음").assertExists()
            compose.onNodeWithTag("list").performScrollToNode(hasText("YouTube Music에서 재생 ▶"))

            compose.onNodeWithText("YouTube Music에서 재생 ▶").performClick()
            var started: Intent? = null
            compose.waitUntil(10_000) {
                scenario.onActivity { started = started ?: shadowOf(it).nextStartedActivity }
                started != null
            }
            assertEquals(YT_MUSIC_PACKAGE, started!!.`package`)
            assertEquals("https://music.youtube.com/watch?v=BzYnNdJhZQw&list=TLGGtest123", started!!.dataString)
        }
    }

    @Test
    fun swapShowsCandidatesAndReplacesTheSong() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.onNodeWithTag("input").performTextReplacement("아이유 - 밤편지\n성시경 - 거리에서")
            compose.onNodeWithText("찾기 ▶").performClick()
            waitForText("거리에서")
            waitForSnackbarGone()
            compose.onNodeWithTag("list").performScrollToNode(hasText("밤편지"))
            compose.onNodeWithText("음원 · 아이유", substring = true).assertExists()
            compose.onAllNodesWithText("바꾸기")[0].performClick()
            waitForText("[MV] IU(아이유) _ Through the Night(밤편지)")
            compose.onNodeWithTag("list").performScrollToNode(hasText("닫기"))
            compose.onNodeWithText("노래방·MR·커버일 수 있어요").assertExists() // 노래방은 맨 아래에 표시
            compose.onNodeWithText("지금 고른 곡").assertExists()
            scenario.screenshot("3-choices")

            compose.onNodeWithTag("list").performScrollToNode(hasText("[MV] IU(아이유) _ Through the Night(밤편지)"))
            compose.onNodeWithText("[MV] IU(아이유) _ Through the Night(밤편지)").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithText("닫기").fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithTag("list").performScrollToNode(hasText("[MV] IU(아이유) _ Through the Night(밤편지)"))
            compose.onNodeWithText("공식 뮤비 · 이지금 [IU Official]", substring = true).assertExists()
            compose.onNodeWithText("입력: 아이유 - 밤편지").assertExists() // 입력 줄은 그대로
            compose.onNodeWithText("2곡", substring = true).assertExists()
        }
    }

    @Test
    fun pasteRemoveAndSaveAsksForLoginOnlyWhenPressed() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.onNodeWithTag("input").performTextReplacement("아이유 - 밤편지\n성시경 - 거리에서")
            compose.onNodeWithText("찾기 ▶").performClick()
            waitForText("거리에서")
            waitForSnackbarGone()
            // 저장은 누르기 전에는 아무 일도 없다
            scenario.onActivity { assertEquals(null, shadowOf(it).nextStartedActivity) }

            compose.onNodeWithTag("list").performScrollToNode(hasText("거리에서"))
            compose.onAllNodesWithText("✕")[0].performClick() // 첫 곡 빼기
            compose.waitUntil(5_000) { compose.onAllNodesWithText("밤편지").fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithText("1곡  ·", substring = true).assertExists()

            compose.onNodeWithTag("list").performScrollToNode(hasText("내 재생목록으로 저장…"))
            compose.onNodeWithText("내 재생목록으로 저장…").performClick()
            compose.onNodeWithTag("list").performScrollToNode(hasText("저장"))
            compose.onNodeWithText("비공개로 저장돼요", substring = true).assertExists()
            scenario.screenshot("2-save")
            compose.onNodeWithText("저장").performClick()
            var started: Intent? = null
            compose.waitUntil(5_000) {
                scenario.onActivity { started = started ?: shadowOf(it).nextStartedActivity }
                started != null
            }
            assertEquals(LoginActivity::class.java.name, started!!.component?.className)
        }
    }

    /** 가짜 AI: 목록을 만들고, 밤편지는 공식 뮤비를 원곡으로, 거리에서는 후보에 원곡이 없다고 하고 웹에서 찾는다. */
    private class FakeAi : SongAi {
        val asked = mutableListOf<List<AiSong>>()
        override fun makeList(request: String) = listOf("아이유 - 밤편지", "성시경 - 거리에서", "없는가수 - 없는노래")
        override fun pickOriginals(songs: List<AiSong>): Map<Int, Int> {
            asked += songs
            return songs.mapIndexed { i, s ->
                i to (if (s.query == "아이유 - 밤편지") s.candidates.indexOfFirst { it.videoId == "MMMMMMMMMMM" } else -1)
            }.toMap()
        }
        override fun findOnWeb(query: String) =
            if (query == "성시경 - 거리에서") WebHit("WWWWWWWWWWW", "거리에서", "성시경") else null
    }

    @Test
    fun aiMakesTheListAndChecksOriginals() {
        val fake = FakeAi()
        AppViewModel.aiForTests = fake
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.onNodeWithTag("aiRequest").performTextReplacement("비 오는 밤 노래 3곡")
            compose.onNodeWithText("AI로 목록 만들고 찾기 ▶").performClick()
            waitForText("AI ✓ 웹에서 찾음", substring = true)
            scenario.screenshot("4-ai")
            // 앱 혼자서는 음원(ATV)을 골랐겠지만 AI 가 공식 뮤비를 원곡으로 골랐다
            compose.onNodeWithTag("list").performScrollToNode(hasText("[MV] IU(아이유) _ Through the Night(밤편지)"))
            compose.onNodeWithText("AI ✓ 공식 뮤비", substring = true).assertExists()
            // 후보에 원곡이 없던 곡은 AI 가 웹에서 찾아 YouTube 에서 확인한 제목으로
            compose.onNodeWithTag("list").performScrollToNode(hasText("[MV] 성시경 - 거리에서"))
            compose.onNodeWithText("AI ✓ 웹에서 찾음 · 성시경 Official", substring = true).assertExists()
            compose.onNodeWithTag("list").performScrollToNode(hasText("원곡을 못 찾음 (AI 확인)", substring = true))
            // AI 에게는 노래방까지 포함한 후보가 갔다
            val bam = fake.asked.flatten().first { it.query == "아이유 - 밤편지" }
            assertEquals(true, bam.candidates.any { it.videoId == "KKKKKKKKKKK" })
            compose.onNodeWithText("2곡 · 못 찾음 1", substring = true).assertExists()
        }
    }

    @Test
    fun aiWithoutKeyOpensSettings() {
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.onNodeWithTag("aiRequest").performTextReplacement("신나는 노래")
            compose.onNodeWithText("AI로 목록 만들기 (API 키 필요)").performClick()
            waitForText("AI 설정 (Claude)")
            compose.onNodeWithTag("aiKey").assertExists()
        }
    }
}
