package com.aiplaylist.app

/** 곡 하나: 검색어, 또는 링크로 직접 준 영상 ID. */
data class SongItem(val query: String, val videoId: String? = null)

/**
 * ChatGPT·Gemini·Claude 등이 쓴 추천 답변에서 곡만 골라낸다. (PC판 ytm_ai.py 의 parse_songs 와 같은 규칙)
 *
 * 번호·글머리표가 붙은 줄이 있으면 그 줄들만 곡으로 보고(앞뒤 인사말 무시), 없으면 빈 줄이 아닌 모든 줄을 곡으로 본다.
 * 정규식의 \w 는 JVM 과 Android 에서 뜻이 달라서 글자 종류를 직접 적는다.
 */
object SongParser {
    private const val W = "[\\p{L}\\p{M}\\p{N}_]"
    private const val NOT_W = "[^\\p{L}\\p{M}\\p{N}_"
    const val MAX_ITEMS = 200

    private val NUM = Regex("""^\s*(?:\(?\d{1,3}\s*[.)\]:．、]|\(\d{1,3}\))\s*""")
    private val SYMBOL_START = Regex("""^\s*$NOT_W\s"'“”‘’「『(\[]""")
    private val LEADING_JUNK = Regex("""^$NOT_W"'“‘「『(\[]+""")
    private val SEP = Regex("""\s+[-–—~/|]\s+|\s*[–—]\s*""")
    private val COLON = Regex("""\s*[:：]\s+""")
    val URL_ID = Regex("""(?:[?&]v=|youtu\.be/|/shorts/|/embed/)([A-Za-z0-9_-]{11})""")
    val VIDEO_ID = Regex("""^[A-Za-z0-9_-]{11}$""")
    private val MD_LINK = Regex("""\[([^\]]+)]\([^)]*\)""")
    private val DOUBLE_QUOTES = Regex("""["“”「」『』«»]""")
    private val SINGLE_QUOTED = Regex("""(?<!$W)['‘]([^'‘’]+)['’](?!$W)""")
    private val LONG_PARENS = Regex("""\s*[(（][^()（）]{21,}[)）]""")
    private val SENTENCE_END = Regex("""[.!?。]$|[요다죠음]$""")
    private val TABLE_SEPARATOR = Regex(""":?-{2,}:?""")
    private val NUMBER_CELL = Regex("""\d{1,3}\.?""")
    private val SPACES = Regex("""\s+""")
    private val BY = Regex("""\sby\s""", RegexOption.IGNORE_CASE)

    private val TABLE_HEAD = setOf(
        "#", "no", "no.", "번호", "순위", "가수", "아티스트", "artist", "제목", "곡명", "곡",
        "노래", "title", "song", "track", "설명", "추천 이유", "이유", "분위기", "앨범", "album",
    )

    // "추천 이유: …" 처럼 곡이 아니라 곡에 붙은 설명 줄의 머리말
    private val LABELS = setOf(
        "추천 이유", "추천이유", "이유", "설명", "분위기", "포인트", "특징", "장르", "앨범", "발매",
        "발매일", "참고", "팁", "한줄평", "한 줄 평", "why", "reason", "mood", "genre", "album",
        "note", "tip", "vibe", "released",
    )

    private fun cleanMarkdown(s: String) =
        MD_LINK.replace(s, "$1").replace("**", "").replace("__", "").replace("`", "")

    private fun stripQuotes(s: String) = SINGLE_QUOTED.replace(DOUBLE_QUOTES.replace(s, ""), "$1")

    private fun isSentence(s: String) = s.length > 40 || SENTENCE_END.containsMatchIn(s.trim())

    private fun cutDescription(s: String): String {
        val parts = SEP.split(s).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size >= 2) { // "가수 - 제목 - 설명" / "가수 - 제목: 설명" / "제목 by 가수 — 설명"
            val second = COLON.split(parts[1], 2)[0].trim()
            return if (BY.containsMatchIn(parts[0]) || isSentence(second)) parts[0] else "${parts[0]} - $second"
        }
        val lr = COLON.split(s, 2)
        if (lr.size == 2) {
            val left = lr[0].trim()
            val right = lr[1].trim()
            return if (isSentence(right)) left else "$left - $right" // "가수: 제목" 도 허용
        }
        return s
    }

    private fun tableRow(line: String): String? {
        val cells = line.trim().trim('|').split("|").map { stripQuotes(cleanMarkdown(it.trim())).trim() }
        if (cells.all { it.isEmpty() || TABLE_SEPARATOR.matches(it) }) return null // |---|---|
        if (cells.any { it.lowercase() in TABLE_HEAD }) return null // 머리글 줄
        val kept = cells.filter { it.isNotEmpty() && !NUMBER_CELL.matches(it) }
        return if (kept.isEmpty()) null else kept.take(2).joinToString(" - ")
    }

    private data class Entry(val isItem: Boolean, val indent: Int, val item: SongItem)

    fun parse(text: String): List<SongItem> {
        val entries = mutableListOf<Entry>()
        for (raw in text.replace("\t", "    ").lines()) {
            var line = raw.trim()
            val indent = raw.length - raw.trimStart().length
            if (line.isEmpty() || listOf("#", "```", "※", ">").any { line.startsWith(it) }) continue
            val m = URL_ID.find(line)
            if (m != null || VIDEO_ID.matches(line)) {
                val vid = m?.groupValues?.get(1) ?: line
                entries += Entry(true, indent, SongItem(vid, vid))
                continue
            }
            if (line.startsWith("|")) {
                tableRow(line)?.let { entries += Entry(true, indent, SongItem(it)) }
                continue
            }
            line = cleanMarkdown(line)
            val isItem = NUM.containsMatchIn(line) || SYMBOL_START.containsMatchIn(line)
            line = NUM.replaceFirst(line, "")
            line = LEADING_JUNK.replaceFirst(line, "").replace("*", "")
            line = LONG_PARENS.replace(stripQuotes(line), "")
            if (line.isBlank() || line.trimEnd().endsWith(":") || line.trimEnd().endsWith("：")) continue
            val label = COLON.split(line, 2)[0].trim().lowercase()
            if (label in LABELS) continue // "추천 이유: …"
            val query = SPACES.replace(cutDescription(line), " ").trim { it in " -–—·" }
            if (query.isNotEmpty()) entries += Entry(isItem, indent, SongItem(query))
        }

        var chosen: List<Entry> = entries
        if (entries.any { it.isItem }) {
            // 번호/글머리표 줄만 곡으로 본다. 들여쓰기 단계가 여럿이면(곡 아래 "- 설명", 또는
            // "1. 감성 발라드" 아래 "- 가수 - 제목") "가수 - 제목" 모양이 가장 많은 단계를 고른다.
            val levels = entries.filter { it.isItem }.groupBy { it.indent / 2 }
            val best = levels.keys.sortedWith(
                compareByDescending<Int> { lv -> levels.getValue(lv).count { " - " in it.item.query } }
                    .thenByDescending { lv -> levels.getValue(lv).size }
                    .thenBy { it },
            ).first()
            chosen = levels.getValue(best)
        }
        val seen = HashSet<String>()
        return chosen.map { it.item }.filter { seen.add(it.query.lowercase()) }.take(MAX_ITEMS)
    }
}
