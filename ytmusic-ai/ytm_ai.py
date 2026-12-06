#!/usr/bin/env python3
"""AI가 추천한 노래 목록을 YouTube Music에서 순서대로 재생하고, 원할 때만 재생목록으로 저장한다.

    python ytm_ai.py                  웹 화면 열기 (붙여넣기 → 바로 재생 → [저장] 버튼)
    python ytm_ai.py 목록.txt         파일 속 목록을 바로 재생 (저장 안 함)
    python ytm_ai.py -                붙여넣은 목록을 바로 재생 (입력 끝: Windows Ctrl+Z, Enter)
    python ytm_ai.py 목록.txt --save "비 오는 밤"   재생목록으로 저장까지
    python ytm_ai.py --login headers.txt            저장 기능용 로그인 (login.bat 이 대신 해 줌)
"""
from __future__ import annotations

import argparse
import ipaddress
import json
import re
import socket
import sys
import threading
import webbrowser
from concurrent.futures import ThreadPoolExecutor
from dataclasses import asdict, dataclass
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlencode, urlparse

HERE = Path(__file__).resolve().parent
AUTH_FILE = HERE / "browser.json"  # 로그인 정보(쿠키). 절대 공유·커밋하지 말 것
INDEX_HTML = HERE / "index.html"
LANGUAGE, LOCATION = "ko", "KR"
QUICK_LIMIT = 50  # watch_videos 임시 목록이 받는 최대 곡 수
MAX_ITEMS = 200
VIDEO_ID = re.compile(r"^[\w-]{11}$")
UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/131.0 Safari/537.36")


# ───────────────────────── AI 답변 → 곡 목록 ─────────────────────────
_NUM = re.compile(r"^\s*(?:\(?\d{1,3}\s*[.)\]:．、]|\(\d{1,3}\))\s*")
_SYMBOL_START = re.compile(r"^\s*[^\w\s\"'“”‘’「『(\[]")
_LEADING_JUNK = re.compile(r"^[^\w\"'“‘「『(\[]+")
_SEP = re.compile(r"\s+[-–—~/|]\s+|\s*[–—]\s*")
_COLON = re.compile(r"\s*[:：]\s+")
_URL_ID = re.compile(r"(?:[?&]v=|youtu\.be/|/shorts/|/embed/)([\w-]{11})")
_TABLE_HEAD = {"#", "no", "no.", "번호", "순위", "가수", "아티스트", "artist", "제목", "곡명", "곡",
               "노래", "title", "song", "track", "설명", "추천 이유", "이유", "분위기", "앨범", "album"}
# "추천 이유: …" 처럼 곡이 아니라 곡에 붙은 설명 줄의 머리말
_LABELS = {"추천 이유", "추천이유", "이유", "설명", "분위기", "포인트", "특징", "장르", "앨범", "발매",
           "발매일", "참고", "팁", "한줄평", "한 줄 평", "why", "reason", "mood", "genre", "album",
           "note", "tip", "vibe", "released"}


@dataclass
class Item:
    query: str
    video_id: str | None = None  # 링크/ID가 직접 주어진 경우


def _clean_markdown(s: str) -> str:
    s = re.sub(r"\[([^\]]+)\]\([^)]*\)", r"\1", s)  # [글자](링크) → 글자
    return s.replace("**", "").replace("__", "").replace("`", "")


def _strip_quotes(s: str) -> str:
    s = re.sub(r"[\"“”「」『』«»]", "", s)
    return re.sub(r"(?<!\w)['‘]([^'‘’]+)['’](?!\w)", r"\1", s)  # '밤편지' → 밤편지 (Don't 는 그대로)


def _drop_long_parens(s: str) -> str:
    # (잔잔한 감성의 발라드라 밤에 듣기 좋아요) 같은 설명 괄호는 검색을 방해한다
    return re.sub(r"\s*[(（][^()（）]{21,}[)）]", "", s)


def _is_sentence(s: str) -> bool:
    return len(s) > 40 or bool(re.search(r"[.!?。]$|[요다죠음]$", s.strip()))


def _cut_description(s: str) -> str:
    parts = [p.strip() for p in _SEP.split(s) if p.strip()]
    if len(parts) >= 2:  # "가수 - 제목 - 설명" / "가수 - 제목: 설명" / "제목 by 가수 — 설명"
        second = _COLON.split(parts[1], 1)[0].strip()
        if re.search(r"\sby\s", parts[0], re.I) or _is_sentence(second):
            return parts[0]
        return f"{parts[0]} - {second}"
    left_right = _COLON.split(s, 1)
    if len(left_right) == 2:
        left, right = (x.strip() for x in left_right)
        return left if _is_sentence(right) else f"{left} - {right}"  # "가수: 제목" 도 허용
    return s


def _table_row(line: str) -> str | None:
    cells = [c.strip() for c in line.strip().strip("|").split("|")]
    cells = [_strip_quotes(_clean_markdown(c)).strip() for c in cells]
    if all(re.fullmatch(r":?-{2,}:?", c) or not c for c in cells):
        return None  # |---|---| 구분선
    if any(c.lower() in _TABLE_HEAD for c in cells):
        return None  # 머리글 줄
    cells = [c for c in cells if c and not re.fullmatch(r"\d{1,3}\.?", c)]
    return " - ".join(cells[:2]) if cells else None


def parse_songs(text: str) -> list[Item]:
    """ChatGPT·Gemini·Claude 등이 쓴 추천 답변에서 곡만 골라낸다.

    번호·글머리표가 붙은 줄이 있으면 그 줄들만 곡으로 보고(앞뒤 인사말 무시),
    없으면 빈 줄이 아닌 모든 줄을 곡으로 본다.
    """
    entries: list[tuple[bool, int, Item]] = []  # (목록 줄인가, 들여쓰기, 곡)
    for raw in text.replace("\t", "    ").splitlines():
        line = raw.strip()
        indent = len(raw) - len(raw.lstrip())
        if not line or line.startswith(("#", "```", "※", ">")):  # 제목줄, 코드블록, 참고 문구
            continue
        m = _URL_ID.search(line)
        if m or VIDEO_ID.fullmatch(line):
            vid = m.group(1) if m else line
            entries.append((True, indent, Item(query=vid, video_id=vid)))
            continue
        if line.startswith("|"):
            row = _table_row(line)
            if row:
                entries.append((True, indent, Item(query=row)))
            continue
        line = _clean_markdown(line)
        is_item = bool(_NUM.match(line) or _SYMBOL_START.match(line))
        line = _NUM.sub("", line, count=1)
        line = _LEADING_JUNK.sub("", line).replace("*", "")
        line = _drop_long_parens(_strip_quotes(line))
        if not line or line.rstrip().endswith((":", "：")):
            continue  # "추천 곡은 다음과 같아요:" 같은 안내 문장
        label = _COLON.split(line, 1)[0].strip().casefold()
        if label in _LABELS:
            continue  # "추천 이유: …"
        query = re.sub(r"\s+", " ", _cut_description(line)).strip(" -–—·")
        if query:
            entries.append((is_item, indent, Item(query=query)))

    if any(e[0] for e in entries):
        # 번호/글머리표 줄만 곡으로 본다. 들여쓰기 단계가 여럿이면(곡 아래 "- 설명", 또는
        # "1. 감성 발라드" 아래 "- 가수 - 제목") "가수 - 제목" 모양이 가장 많은 단계를 고른다.
        levels: dict[int, list] = {}
        for e in entries:
            if e[0]:
                levels.setdefault(e[1] // 2, []).append(e)
        best = max(levels, key=lambda lv: (sum(" - " in e[2].query for e in levels[lv]),
                                           len(levels[lv]), -lv))
        entries = levels[best]
    seen: set[str] = set()
    items: list[Item] = []
    for *_, item in entries:
        key = item.query.casefold()
        if key not in seen:
            seen.add(key)
            items.append(item)
    return items[:MAX_ITEMS]


# ───────────────────────── YouTube Music 검색 ─────────────────────────
@dataclass
class Track:
    query: str
    videoId: str | None = None
    title: str = ""
    artist: str = ""
    album: str = ""
    duration: str = ""
    thumb: str = ""
    note: str = ""


_local = threading.local()


def _client():
    from ytmusicapi import YTMusic  # 검색은 로그인 없이 된다

    if not hasattr(_local, "yt"):
        _local.yt = YTMusic(language=LANGUAGE, location=LOCATION)
    return _local.yt


def _thumb(thumbs) -> str:
    return thumbs[0]["url"] if thumbs else ""


def _from_result(query: str, r: dict) -> Track:
    return Track(
        query=query,
        videoId=r["videoId"],
        title=r.get("title") or "",
        artist=", ".join(a["name"] for a in r.get("artists") or [] if a.get("name")),
        album=(r.get("album") or {}).get("name") or "",
        duration=r.get("duration") or "",
        thumb=_thumb(r.get("thumbnails")),
    )


# 검색 결과 고르기: 노래방·MR·커버·1시간 반복 같은 것은 피하고, 공식 음원/뮤비를 고른다.
# 단, 입력에 그 낱말이 들어 있으면(예: "24시간이 모자라", "Mr. Brightside") 감점하지 않는다.
_BAD = re.compile(r"노래방|karaoke|\bMR\b|\binst(?:rumental)?\b|반주|커버|\bcover\b|reaction|리액션|"
                  r"\d+\s*시간|\d+\s*hours?\b|\bloop\b|티저|teaser|sped\s*up|slowed|\b8d\b|강좌|"
                  r"tutorial|lesson|악보|piano\s*ver", re.I)
_GOOD = re.compile(r"official|\bM/?V\b|뮤직\s*비디오|\baudio\b|topic", re.I)


def score_result(query: str, title: str, artist: str, video_type: str | None) -> int:
    text = f"{title} {artist}".casefold()
    q = query.casefold()
    score = 0
    if any(m.group(0).casefold() not in q for m in _BAD.finditer(text)):
        score -= 5
    if _GOOD.search(text):
        score += 2
    score += {"MUSIC_VIDEO_TYPE_ATV": 3, "MUSIC_VIDEO_TYPE_OMV": 2}.get(video_type or "", 0)
    tokens = {t for t in re.split(r"[\s\-–—~/|,()\[\]]+", q) if len(t) >= 2}
    return score + sum(t in text for t in tokens)


def find_track(item: Item) -> Track:
    yt = _client()
    if item.video_id:  # 링크로 준 곡은 검색하지 않고 정보만 가져온다
        try:
            d = yt.get_song(item.video_id).get("videoDetails") or {}
            secs = int(d.get("lengthSeconds") or 0)
            return Track(query=item.query, videoId=item.video_id, title=d.get("title", item.video_id),
                         artist=d.get("author", ""), duration=f"{secs // 60}:{secs % 60:02d}" if secs else "",
                         thumb=_thumb((d.get("thumbnail") or {}).get("thumbnails")))
        except Exception:
            return Track(query=item.query, videoId=item.video_id, title=item.video_id)
    last_error = ""
    best: tuple[int, Track] | None = None
    for kind in ("songs", "videos"):  # 음원이 없거나 엉뚱하면 뮤직비디오에서
        try:
            results = [r for r in yt.search(item.query, filter=kind, limit=5) if r.get("videoId")][:5]
        except Exception as e:  # 한 곡이 실패해도 나머지는 계속
            last_error = str(e)[:120]
            continue
        for r in results:
            t = _from_result(item.query, r)
            s = score_result(item.query, t.title, t.artist, r.get("videoType"))
            if kind == "videos":
                t.note = "음원이 없어 영상으로 찾음"
            if best is None or s > best[0]:
                best = (s, t)
        if best and best[0] >= 0:
            break
    if best:
        return best[1]
    return Track(query=item.query, note=f"못 찾음 {last_error}".strip())


def search_all(items: list[Item], progress=None) -> list[Track]:
    with ThreadPoolExecutor(max_workers=6) as pool:
        tracks = []
        for i, t in enumerate(pool.map(find_track, items), 1):
            tracks.append(t)
            if progress:
                progress(i, len(items), t)
    seen: set[str] = set()
    for t in tracks:  # 서로 다른 줄이 같은 곡으로 찾아지면 한 번만 재생
        if t.videoId and t.videoId in seen:
            t.videoId, t.note = None, "위에 있는 곡과 같아서 뺌"
        elif t.videoId:
            seen.add(t.videoId)
    return tracks


# ───────────────────────── 바로 재생 (저장 안 함) ─────────────────────────
def quick_links(video_ids: list[str]) -> dict:
    """로그인·저장 없이 순서대로 재생되는 임시 목록 링크를 만든다 (처음 50곡까지).

    youtube.com/watch_videos 는 영상 ID 목록을 받아 임시 재생목록(TLGG…)으로 넘겨 준다.
    그 목록 ID를 music.youtube.com 주소에 붙이면 YouTube Music(앱)에서 순서대로 재생된다.
    """
    import requests

    ids = [v for v in video_ids if VIDEO_ID.fullmatch(v)][:QUICK_LIMIT]
    if not ids:
        raise ValueError("재생할 곡이 없습니다")
    raw = "https://www.youtube.com/watch_videos?" + urlencode({"video_ids": ",".join(ids)})
    out = {"youtube": raw, "music": None, "count": len(ids), "truncated": len(video_ids) > QUICK_LIMIT}
    try:
        r = requests.get(raw, allow_redirects=False, timeout=10, headers={
            "User-Agent": UA, "Accept-Language": "ko-KR,ko;q=0.9", "Cookie": "SOCS=CAI; CONSENT=YES+"})
        q = parse_qs(urlparse(r.headers.get("Location", "")).query)
        if q.get("list"):
            params = urlencode({"v": q.get("v", [ids[0]])[0], "list": q["list"][0]})
            out["youtube"] = f"https://www.youtube.com/watch?{params}"
            out["music"] = f"https://music.youtube.com/watch?{params}"
    except requests.RequestException:
        pass  # 임시 목록 ID를 못 받아도 youtube 링크는 그대로 동작
    return out


# ───────────────────────── 원할 때만: 재생목록으로 저장 ─────────────────────────
class NotLoggedIn(Exception):
    pass


def default_title() -> str:
    return f"AI 추천 {datetime.now():%Y-%m-%d %H:%M}"


def save_playlist(video_ids: list[str], title: str = "", description: str = "",
                  privacy: str = "PRIVATE") -> dict:
    if not AUTH_FILE.exists():
        raise NotLoggedIn("저장하려면 먼저 login.bat 으로 한 번 로그인하세요 (README의 '저장 기능 켜기').")
    from ytmusicapi import YTMusic

    ids = list(dict.fromkeys(v for v in video_ids if VIDEO_ID.fullmatch(v)))
    if not ids:
        raise ValueError("저장할 곡이 없습니다")
    title = re.sub(r"[<>]", "", title).strip()[:150] or default_title()
    yt = YTMusic(str(AUTH_FILE))
    res = yt.create_playlist(title, description or "AI 추천 목록 (ytmusic-ai로 만듦)",
                             privacy_status=privacy, video_ids=ids)
    if not isinstance(res, str):
        raise RuntimeError(f"YouTube Music이 저장을 거절했습니다: {str(res)[:300]}")
    return {"playlistId": res, "title": title, "count": len(ids),
            "url": f"https://music.youtube.com/playlist?list={res}"}


def login(headers_path: Path) -> None:
    """브라우저에서 복사한 요청 헤더로 browser.json 을 만든다."""
    from ytmusicapi import YTMusic, setup

    text = headers_path.read_text(encoding="utf-8-sig")
    raw = "\n".join(l for l in text.splitlines() if l.strip() and not l.lstrip().startswith("#"))
    if not raw:
        raise SystemExit("headers.txt 가 비어 있습니다. README의 '저장 기능 켜기'대로 헤더를 붙여넣어 주세요.")
    try:
        setup(filepath=str(AUTH_FILE), headers_raw=raw)
    except Exception as e:  # cookie / x-goog-authuser 줄이 빠진 경우 등
        raise SystemExit(f"헤더를 읽지 못했습니다: {e}\n"
                         "music.youtube.com 에 로그인한 상태에서 browse 요청의 요청 헤더 전체를 복사해 주세요.")
    try:
        YTMusic(str(AUTH_FILE)).get_library_playlists(limit=1)
    except Exception as e:
        AUTH_FILE.unlink(missing_ok=True)
        raise SystemExit(f"로그인 확인에 실패했습니다 ({e}). music.youtube.com 에 로그인된 창에서 다시 복사해 주세요.")


# ───────────────────────── 웹 화면 ─────────────────────────
class Handler(BaseHTTPRequestHandler):
    server_version = "ytm-ai"
    allow_lan = False

    def log_message(self, *args):
        pass

    def _host_ok(self) -> bool:
        host = (self.headers.get("Host") or "").rsplit(":", 1)[0].strip("[]")
        if host in ("127.0.0.1", "localhost", "::1"):
            return True
        if self.allow_lan:  # 휴대폰에서 IP로 접속하는 경우만 (DNS rebinding 방지)
            try:
                ipaddress.ip_address(host)
                return True
            except ValueError:
                pass
        return False

    def _send(self, code: int, body: bytes, ctype: str):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def _json(self, code: int, obj):
        self._send(code, json.dumps(obj, ensure_ascii=False).encode(), "application/json; charset=utf-8")

    def do_GET(self):
        if not self._host_ok():
            return self._json(403, {"error": "forbidden"})
        path = urlparse(self.path).path
        if path in ("/", "/index.html"):
            return self._send(200, INDEX_HTML.read_bytes(), "text/html; charset=utf-8")
        if path == "/api/status":
            return self._json(200, {"loggedIn": AUTH_FILE.exists(), "defaultTitle": default_title()})
        self._json(404, {"error": "not found"})

    def do_POST(self):
        # 다른 웹사이트가 몰래 내 계정에 재생목록을 만들지 못하도록 사용자 정의 헤더를 요구한다
        if not self._host_ok() or self.headers.get("X-YTM-AI") != "1":
            return self._json(403, {"error": "forbidden"})
        length = int(self.headers.get("Content-Length") or 0)
        if length > 1_000_000:
            return self._json(413, {"error": "목록이 너무 깁니다"})
        try:
            body = json.loads(self.rfile.read(length) or b"{}")
            path = urlparse(self.path).path
            if path == "/api/search":
                items = parse_songs(str(body.get("text", "")))
                if not items:
                    return self._json(400, {"error": "목록에서 곡을 찾지 못했습니다. 한 줄에 한 곡씩 넣어 주세요."})
                return self._json(200, {"tracks": [asdict(t) for t in search_all(items)]})
            ids = [str(v) for v in body.get("ids", [])]
            if path == "/api/quick":
                return self._json(200, quick_links(ids))
            if path == "/api/save":
                return self._json(200, save_playlist(ids, str(body.get("title", ""))))
            self._json(404, {"error": "not found"})
        except NotLoggedIn as e:
            self._json(401, {"error": str(e)})
        except Exception as e:
            self._json(500, {"error": f"{type(e).__name__}: {e}"})


def lan_ip() -> str:
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("10.255.255.255", 1))  # 실제로 보내지는 않음
            return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"


def serve(port: int, lan: bool, open_browser: bool) -> None:
    Handler.allow_lan = lan
    host = "0.0.0.0" if lan else "127.0.0.1"
    for p in range(port, port + 10):
        try:
            httpd = ThreadingHTTPServer((host, p), Handler)
            break
        except OSError:
            continue
    else:
        raise SystemExit(f"{port}~{port + 9} 포트가 모두 사용 중입니다")
    url = f"http://127.0.0.1:{p}/"
    print(f"\n  ▶ 열렸습니다: {url}")
    if lan:
        print(f"  ▶ 같은 와이파이의 휴대폰에서: http://{lan_ip()}:{p}/")
    print("  (이 창을 닫으면 앱이 꺼집니다)\n")
    if open_browser:
        threading.Timer(0.6, webbrowser.open, args=(url,)).start()
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass


# ───────────────────────── 명령줄 ─────────────────────────
def run_cli(args) -> None:
    text = sys.stdin.read() if args.input == "-" else Path(args.input).read_text(encoding="utf-8-sig")
    items = parse_songs(text)
    if not items:
        raise SystemExit("목록에서 곡을 찾지 못했습니다. 한 줄에 한 곡씩 넣어 주세요.")
    print(f"{len(items)}곡을 YouTube Music에서 찾는 중...\n")

    def show(i, n, t: Track):
        found = f"{t.title} / {t.artist}" if t.videoId else "✗ " + (t.note or "못 찾음")
        print(f"  {i:>2}/{n}  {t.query}  →  {found}")

    tracks = search_all(items, progress=show)
    ids = [t.videoId for t in tracks if t.videoId]
    print(f"\n찾은 곡: {len(ids)} / {len(tracks)}")
    if not ids:
        return
    if args.save is not None:
        r = save_playlist(ids, args.save, privacy=args.privacy)
        print(f"\n재생목록 '{r['title']}' 저장 ({r['count']}곡): {r['url']}")
        url = r["url"]
    else:
        q = quick_links(ids)
        print("\n바로 재생 (저장 안 됨):")
        print(f"  YouTube Music: {q['music'] or '(만들지 못함 — 아래 YouTube 링크 사용)'}")
        print(f"  YouTube      : {q['youtube']}")
        if q["truncated"]:
            print(f"  ※ 바로 재생은 처음 {QUICK_LIMIT}곡까지만 됩니다. 전부 들으려면 --save 를 쓰세요.")
        url = q["music"] or q["youtube"]
    if not args.no_open:
        webbrowser.open(url)


def main(argv=None) -> None:
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(errors="replace")
        except AttributeError:
            pass
    ap = argparse.ArgumentParser(description="AI 추천 노래 목록 → YouTube Music 순서대로 재생")
    ap.add_argument("input", nargs="?", help="목록 파일 (- 는 붙여넣기). 없으면 웹 화면을 연다")
    ap.add_argument("--save", nargs="?", const="", metavar="제목",
                    help="내 YouTube Music에 재생목록으로 저장 (원할 때만)")
    ap.add_argument("--privacy", default="PRIVATE", choices=["PRIVATE", "UNLISTED", "PUBLIC"])
    ap.add_argument("--login", metavar="headers.txt", help="저장 기능용 로그인 정보 만들기")
    ap.add_argument("--port", type=int, default=8765)
    ap.add_argument("--lan", action="store_true", help="같은 와이파이의 휴대폰에서도 접속 허용")
    ap.add_argument("--no-open", action="store_true", help="브라우저를 자동으로 열지 않음")
    args = ap.parse_args(argv)

    if args.login:
        login(Path(args.login))
        print("로그인 완료! 이제 [재생목록으로 저장] 버튼을 쓸 수 있습니다.")
    elif args.input:
        run_cli(args)
    else:
        serve(args.port, args.lan, not args.no_open)


if __name__ == "__main__":
    main()
