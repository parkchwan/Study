package com.aiplaylist.app

import org.junit.Assert.assertEquals
import org.junit.Test

/** PC판 test_ytm_ai.py 와 같은 입력·같은 결과. */
class SongParserTest {
    private fun queries(text: String) = SongParser.parse(text).map { it.query }

    @Test
    fun typicalKoreanAnswerIgnoresGreetingAndDescriptions() {
        val text = """
            비 오는 밤에 어울리는 노래를 추천해 드릴게요! 🎧

            1. **아이유 - 밤편지**: 잔잔한 멜로디가 비 오는 밤과 잘 어울려요.
            2. 성시경 – 거리에서 (쓸쓸한 감성이 돋보이는 발라드로 밤에 듣기 좋습니다)
            3. "Rain" by 태연 — 빗소리 같은 피아노가 인상적인 곡
            4) 에픽하이 - 우산 (feat. 윤하)

            즐거운 감상 되세요!
        """.trimIndent()
        assertEquals(
            listOf("아이유 - 밤편지", "성시경 - 거리에서", "Rain by 태연", "에픽하이 - 우산 (feat. 윤하)"),
            queries(text),
        )
    }

    @Test
    fun nestedDescriptionBulletsAreDropped() {
        val text = "1. 아이유 - 밤편지\n   - 추천 이유: 조용한 밤에 딱이에요\n   - 잔잔한 어쿠스틱 기타가 돋보입니다.\n" +
            "2. Queen - Bohemian Rhapsody\n   - 분위기: 웅장함"
        assertEquals(listOf("아이유 - 밤편지", "Queen - Bohemian Rhapsody"), queries(text))
    }

    @Test
    fun songsNestedUnderCategoryHeadings() {
        val text = "**1. 감성 발라드**\n   - 아이유 - 밤편지\n   - 성시경 - 거리에서\n**2. 시티팝**\n" +
            "   - 김현철 - 오랜만에\n   - Mariya Takeuchi - Plastic Love"
        assertEquals(
            listOf("아이유 - 밤편지", "성시경 - 거리에서", "김현철 - 오랜만에", "Mariya Takeuchi - Plastic Love"),
            queries(text),
        )
    }

    @Test
    fun plainLinesWithoutNumbers() {
        assertEquals(
            listOf("아이유 - 밤편지", "NewJeans - Ditto", "Don't Stop Me Now - Queen"),
            queries("아이유 - 밤편지\nNewJeans - Ditto\n\nDon't Stop Me Now - Queen\n"),
        )
    }

    @Test
    fun markdownTable() {
        val text = "| 번호 | 가수 | 제목 | 추천 이유 |\n|---|---|---|---|\n| 1 | 아이유 | 밤편지 | 잔잔함 |\n| 2 | 태연 | Rain | 빗소리 |"
        assertEquals(listOf("아이유 - 밤편지", "태연 - Rain"), queries(text))
    }

    @Test
    fun linksIdsAndDuplicates() {
        val text = "- https://music.youtube.com/watch?v=BzYnNdJhZQw&si=x\n- https://youtu.be/dQw4w9WgXcQ\n" +
            "- 아이유 - 밤편지\n- 아이유 - 밤편지"
        assertEquals(
            listOf(SongItem("BzYnNdJhZQw", "BzYnNdJhZQw"), SongItem("dQw4w9WgXcQ", "dQw4w9WgXcQ"), SongItem("아이유 - 밤편지")),
            SongParser.parse(text),
        )
    }

    @Test
    fun quotedTitlesAndArtistColonTitle() {
        assertEquals(
            listOf("아이유 밤편지", "태연 - Rain", "夜に駆ける - YOASOBI"),
            queries("1. 아이유 '밤편지'\n2. 태연: Rain\n3. 『夜に駆ける』 - YOASOBI"),
        )
    }

    @Test
    fun emojiBulletsAndChatGptStyle() {
        val text = "🎵 아이유 – 밤편지\n🎵 Rain – 태연\n\n※ 일부 곡은 지역에 따라 없을 수 있어요."
        assertEquals(listOf("아이유 - 밤편지", "Rain - 태연"), queries(text))
    }
}
