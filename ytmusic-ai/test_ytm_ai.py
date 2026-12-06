"""파서·링크·저장 흐름 테스트. 네트워크 없이 돈다:  python -m pytest ytmusic-ai -q"""
import json
import sys
import threading
import urllib.request
from pathlib import Path
from unittest import mock

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import ytm_ai  # noqa: E402


def queries(text):
    return [i.query for i in ytm_ai.parse_songs(text)]


def test_typical_korean_answer_ignores_greeting_and_descriptions():
    text = """비 오는 밤에 어울리는 노래를 추천해 드릴게요! 🎧

1. **아이유 - 밤편지**: 잔잔한 멜로디가 비 오는 밤과 잘 어울려요.
2. 성시경 – 거리에서 (쓸쓸한 감성이 돋보이는 발라드로 밤에 듣기 좋습니다)
3. "Rain" by 태연 — 빗소리 같은 피아노가 인상적인 곡
4) 에픽하이 - 우산 (feat. 윤하)

즐거운 감상 되세요!"""
    assert queries(text) == [
        "아이유 - 밤편지",
        "성시경 - 거리에서",
        "Rain by 태연",
        "에픽하이 - 우산 (feat. 윤하)",
    ]


def test_nested_description_bullets_are_dropped():
    text = """1. 아이유 - 밤편지
   - 추천 이유: 조용한 밤에 딱이에요
   - 잔잔한 어쿠스틱 기타가 돋보입니다.
2. Queen - Bohemian Rhapsody
   - 분위기: 웅장함"""
    assert queries(text) == ["아이유 - 밤편지", "Queen - Bohemian Rhapsody"]


def test_songs_nested_under_category_headings():
    text = """**1. 감성 발라드**
   - 아이유 - 밤편지
   - 성시경 - 거리에서
**2. 시티팝**
   - 김현철 - 오랜만에
   - Mariya Takeuchi - Plastic Love"""
    assert queries(text) == ["아이유 - 밤편지", "성시경 - 거리에서", "김현철 - 오랜만에",
                             "Mariya Takeuchi - Plastic Love"]


def test_plain_lines_without_numbers():
    text = "아이유 - 밤편지\nNewJeans - Ditto\n\nDon't Stop Me Now - Queen\n"
    assert queries(text) == ["아이유 - 밤편지", "NewJeans - Ditto", "Don't Stop Me Now - Queen"]


def test_markdown_table():
    text = """| 번호 | 가수 | 제목 | 추천 이유 |
|---|---|---|---|
| 1 | 아이유 | 밤편지 | 잔잔함 |
| 2 | 태연 | Rain | 빗소리 |"""
    assert queries(text) == ["아이유 - 밤편지", "태연 - Rain"]


def test_links_and_ids_and_duplicates():
    text = """- https://music.youtube.com/watch?v=BzYnNdJhZQw&si=x
- https://youtu.be/dQw4w9WgXcQ
- 아이유 - 밤편지
- 아이유 - 밤편지"""
    items = ytm_ai.parse_songs(text)
    assert [(i.query, i.video_id) for i in items] == [
        ("BzYnNdJhZQw", "BzYnNdJhZQw"), ("dQw4w9WgXcQ", "dQw4w9WgXcQ"), ("아이유 - 밤편지", None)]


def test_quoted_titles_and_artist_colon_title():
    assert queries("1. 아이유 '밤편지'\n2. 태연: Rain\n3. 『夜に駆ける』 - YOASOBI") == [
        "아이유 밤편지", "태연 - Rain", "夜に駆ける - YOASOBI"]


def test_search_falls_back_to_videos_and_dedupes(monkeypatch):
    class FakeYT:
        def search(self, q, filter, limit):
            if q == "없는 곡":
                return []
            if filter == "songs" and q != "라이브만":
                return [{"videoId": "AAAAAAAAAAA", "title": "밤편지", "artists": [{"name": "아이유"}],
                         "album": {"name": "Palette"}, "duration": "4:13", "thumbnails": [{"url": "t"}]}]
            if filter == "videos":
                return [{"videoId": "BBBBBBBBBBB", "title": "라이브", "artists": [{"name": "X"}]}]
            return []

    monkeypatch.setattr(ytm_ai, "_client", lambda: FakeYT())
    items = [ytm_ai.Item(q) for q in ["아이유 - 밤편지", "IU 밤편지", "라이브만", "없는 곡"]]
    tracks = ytm_ai.search_all(items)
    assert [t.videoId for t in tracks] == ["AAAAAAAAAAA", None, "BBBBBBBBBBB", None]
    assert tracks[0].artist == "아이유" and tracks[0].album == "Palette"
    assert "같아서" in tracks[1].note and "영상" in tracks[2].note and "못 찾음" in tracks[3].note


def test_search_avoids_karaoke_and_mr_videos(monkeypatch):
    class FakeYT:
        def search(self, q, filter, limit):
            if filter == "songs":
                return []  # 음원 검색이 비었을 때 (실제로 겪은 경우)
            return [
                {"videoId": "KKKKKKKKKKK", "title": "[노래방] 성시경 - 거리에서 MR (남-2key)", "artists": [{"name": "하다지 MR"}]},
                {"videoId": "LLLLLLLLLLL", "title": "성시경 - 거리에서 [가사/Lyrics]", "artists": [{"name": "웅키"}]},
                {"videoId": "OOOOOOOOOOO", "title": "성시경 (Sung Si Kyung) - 거리에서 Official Audio",
                 "artists": [{"name": "성시경"}], "videoType": "MUSIC_VIDEO_TYPE_OMV"},
            ]

    monkeypatch.setattr(ytm_ai, "_client", lambda: FakeYT())
    assert ytm_ai.find_track(ytm_ai.Item("성시경 - 거리에서")).videoId == "OOOOOOOOOOO"
    # 입력에 들어 있는 낱말은 감점하지 않는다
    assert ytm_ai.score_result("The Killers - Mr. Brightside", "Mr. Brightside", "The Killers", None) > 0
    assert ytm_ai.score_result("선미 - 24시간이 모자라", "24시간이 모자라", "선미", None) > 0
    assert ytm_ai.score_result("선미 - 보름달", "보름달 1시간 반복", "x", None) < 0


def test_never_picks_karaoke_even_listed_as_song(monkeypatch):
    class FakeYT:
        def search(self, q, filter, limit):
            if filter == "songs":  # 노래방 반주가 '노래'로 나온 경우 (실제로 겪음)
                return [{"videoId": "TTTTTTTTTTT", "title": "[TJ노래방 / MR Live] 밤편지 - IU",
                         "artists": [{"name": "TJ Karaoke"}], "videoType": "MUSIC_VIDEO_TYPE_ATV"}]
            if q == "성시경 - 거리에서":
                return [{"videoId": "KKKKKKKKKKK", "title": "[금영노래방] 거리에서 - 성시경", "artists": [{"name": "KY"}]}]
            return [
                {"videoId": "SSSSSSSSSSS", "title": "아이유(IU) - 밤편지 | 2017 SBS 가요대전", "artists": [{"name": "SBS"}]},
                {"videoId": "LLLLLLLLLLL", "title": "아이유(IU) - 밤편지 [가사/Lyrics]", "artists": [{"name": "웅키"}]},
            ]

    monkeypatch.setattr(ytm_ai, "_client", lambda: FakeYT())
    assert ytm_ai.find_track(ytm_ai.Item("아이유 - 밤편지")).videoId == "LLLLLLLLLLL"
    t = ytm_ai.find_track(ytm_ai.Item("성시경 - 거리에서"))
    assert t.videoId is None and t.note.startswith("원곡을 못 찾음")
    assert not ytm_ai.is_unwanted("아이유 밤편지 MR", "[TJ노래방] 밤편지 MR", "TJ")  # MR 을 찾으면 허용
    assert not ytm_ai.is_unwanted("Mr.Children - Tomorrow never knows", "Tomorrow never knows", "Mr.Children")
    assert ytm_ai.LOCATION == ""


def test_quick_links_builds_music_url_from_redirect(monkeypatch):
    import requests

    class Resp:
        headers = {"Location": "https://www.youtube.com/watch?v=AAAAAAAAAAA&list=TLGGabc123"}

    seen = {}
    monkeypatch.setattr(requests, "get", lambda url, **kw: seen.setdefault("url", url) and Resp())
    out = ytm_ai.quick_links(["AAAAAAAAAAA", "BBBBBBBBBBB", "bad id"])
    assert "video_ids=AAAAAAAAAAA%2CBBBBBBBBBBB" in seen["url"]
    assert out["music"] == "https://music.youtube.com/watch?v=AAAAAAAAAAA&list=TLGGabc123"
    assert out["count"] == 2 and not out["truncated"]


def test_quick_links_without_network_still_gives_youtube_link(monkeypatch):
    import requests

    def boom(*a, **k):
        raise requests.ConnectionError("offline")

    monkeypatch.setattr(requests, "get", boom)
    ids = [f"{i:011d}" for i in range(60)]
    out = ytm_ai.quick_links(ids)
    assert out["music"] is None and out["youtube"].startswith("https://www.youtube.com/watch_videos?")
    assert out["count"] == 50 and out["truncated"]


def test_save_requires_login_and_only_runs_when_asked(tmp_path, monkeypatch):
    monkeypatch.setattr(ytm_ai, "AUTH_FILE", tmp_path / "browser.json")
    with pytest.raises(ytm_ai.NotLoggedIn):
        ytm_ai.save_playlist(["AAAAAAAAAAA"], "테스트")

    (tmp_path / "browser.json").write_text("{}")
    created = {}

    class FakeYT:
        def __init__(self, auth):
            created["auth"] = auth

        def create_playlist(self, title, desc, privacy_status, video_ids):
            created.update(title=title, privacy=privacy_status, ids=video_ids)
            return "PLxyz"

    monkeypatch.setitem(sys.modules, "ytmusicapi", mock.Mock(YTMusic=FakeYT))
    r = ytm_ai.save_playlist(["AAAAAAAAAAA", "AAAAAAAAAAA", "BBBBBBBBBBB"], "<비> 오는 밤")
    assert r["url"] == "https://music.youtube.com/playlist?list=PLxyz"
    assert created["title"] == "비 오는 밤" and created["privacy"] == "PRIVATE"
    assert created["ids"] == ["AAAAAAAAAAA", "BBBBBBBBBBB"]


@pytest.fixture
def server(monkeypatch):
    srv = ytm_ai.ThreadingHTTPServer(("127.0.0.1", 0), ytm_ai.Handler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    yield f"http://127.0.0.1:{srv.server_address[1]}"
    srv.shutdown()


def post(url, body, headers=None):
    req = urllib.request.Request(url, json.dumps(body).encode(), method="POST",
                                 headers={"Content-Type": "application/json", **(headers or {})})
    try:
        with urllib.request.urlopen(req) as r:
            return r.status, json.loads(r.read())
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read())


def test_web_server_page_search_and_csrf_guard(server, monkeypatch):
    with urllib.request.urlopen(server + "/") as r:
        assert "AI 추천곡" in r.read().decode()
    # 사용자 정의 헤더 없는 요청(다른 사이트가 보낸 폼 등)은 거절
    assert post(server + "/api/save", {"ids": ["AAAAAAAAAAA"]})[0] == 403

    monkeypatch.setattr(ytm_ai, "search_all",
                        lambda items: [ytm_ai.Track(query=i.query, videoId="AAAAAAAAAAA") for i in items])
    code, body = post(server + "/api/search", {"text": "1. 아이유 - 밤편지"}, {"X-YTM-AI": "1"})
    assert code == 200 and body["tracks"][0]["query"] == "아이유 - 밤편지"


def test_web_server_save_without_login_explains(server, tmp_path, monkeypatch):
    monkeypatch.setattr(ytm_ai, "AUTH_FILE", tmp_path / "none.json")
    code, body = post(server + "/api/save", {"ids": ["AAAAAAAAAAA"]}, {"X-YTM-AI": "1"})
    assert code == 401 and "login.bat" in body["error"]
