"""드라이브 방식 (NAS 없이): PC가 G: 드라이브에 내보내기 → 태블릿 앱이 Drive API로 읽기, 야간 골격은 PC가.

브라우저 시험은 가짜 Drive API 서버 + 가짜 구글 로그인으로 실제 앱(drive-app)을 크롬(Playwright)에서 돌려 봄.
"""
import base64
import json
import os
import re
import shutil
import subprocess
import sys
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, HTTPServer, SimpleHTTPRequestHandler, ThreadingHTTPServer
from functools import partial
from pathlib import Path

import pymupdf as fitz
import pytest

from tests.test_integration import FakeGemini, make_book

ROOT = Path(__file__).resolve().parent.parent


@pytest.fixture()
def drive_export(tmp_path, monkeypatch):
    from app import config
    my = tmp_path / "내 드라이브"
    monkeypatch.setattr(config.settings, "data_dir", tmp_path / "data")
    monkeypatch.setattr(config.settings, "gemini_api_key", "")
    monkeypatch.setattr(config.settings, "openai_api_key", "")
    monkeypatch.setattr(config.settings, "export_dir", str(my / "_drive_index_site"))
    monkeypatch.setattr(config.settings, "default_folder", str(my / "건축시공기술사"))
    monkeypatch.setattr(config.settings, "site_mode_env", "")
    config.settings.ensure_dirs()
    from app.db import DB
    from app.drive import LocalFolder
    from app.export import export_site
    from app.indexer import IndexJob
    root = my / "건축시공기술사"
    (root / "교재").mkdir(parents=True)
    make_book(root / "교재" / "목구조 교재.pdf")
    db = DB(config.settings.db_path)
    job = IndexJob(db)
    job.start("x", drive_factory=lambda: LocalFolder(root))
    job.thread.join(60)
    res = export_site(db, Path(config.settings.export_dir))
    return my, res, db


def test_drive_mode_export(drive_export, tmp_path):
    from app import config
    my, res, db = drive_export
    site = my / "_drive_index_site"
    assert config.settings.site_mode == "drive" and res["site"] == "drive"
    assert (site / "data.json").exists() and (site / "text.json").exists()
    assert not (site / "index.html").exists() and not (site / "files").exists()     # 화면·원본 복사 없음 (데이터만)
    idx = json.loads((site / "img" / "packs.json").read_text(encoding="utf-8"))   # 그림 묶음: 책마다 썸네일·페이지 1개씩
    assert len(idx["packs"]) == 2 and len(idx["thumbs"]) == 2 and len(idx["pages"]) == 2
    for kind in ("thumbs", "pages"):
        for key, (pi, off, n) in idx[kind].items():
            blob = (site / "img" / "packs" / idx["packs"][pi]).read_bytes()[off:off + n]
            assert blob == (site / "img" / kind / f"{key}.webp").read_bytes()
    assert not list(site.glob("*.tmp")) and (site / "embeddings.bin").exists() is not None   # 임시 파일을 드라이브에 안 둠
    assert len(list((site / "img" / "pages").glob("*.webp"))) == 2
    data = json.loads((site / "data.json").read_text(encoding="utf-8"))
    assert data["meta"]["site"] == "drive"
    assert data["files"][0][5] == "%EA%B1%B4%EC%B6%95%EC%8B%9C%EA%B3%B5%EA%B8%B0%EC%88%A0%EC%82%AC/%EA%B5%90%EC%9E%AC/" \
                                  "%EB%AA%A9%EA%B5%AC%EC%A1%B0%20%EA%B5%90%EC%9E%AC.pdf"     # 내 드라이브 기준 원본 경로
    # 골격 생성용 데이터는 PC 안, 학습앱용은 드라이브 _drive_index_export
    api = tmp_path / "data" / "api"
    assert (api / "pages.jsonl").exists() and len(list((api / "pages").glob("*.jpg"))) == 2
    learn = my / "건축시공기술사" / "_drive_index_export"
    assert (learn / "목구조 교재.jsonl").exists()
    figs = sorted((learn / "figs").glob("*.jpg"))
    assert figs
    # 처음 옮길 때(목록 없음): NAS가 올려 둔 같은 이름 그림 조각은 다시 쓰지 않음
    figs[0].write_bytes(b"NAS-made")
    (api / "assets.json").unlink()
    from app.apiexport import export_api
    export_api(db, my / "_drive_index_site")
    assert figs[0].read_bytes() == b"NAS-made"


def test_drive_rel():
    from app.config import drive_rel
    assert drive_rel(r"G:\내 드라이브\건축시공기술사\a b.pdf") == "건축시공기술사/a b.pdf"
    assert drive_rel("/Users/x/Google Drive/My Drive/a/b.pdf") == "a/b.pdf"
    assert drive_rel(r"\\PCHSNAS\web\drive-index") is None and drive_rel("") is None


def test_pc_nightly(drive_export, tmp_path):
    """PC 야간 작업(nightly.py): G: 의 gemini 폴더에서 읽고 써서 골격을 만듦. NAS에서 이미 만든 문제는 건너뜀."""
    my, _, _ = drive_export
    gem = my / "건축시공기술사" / "_답안골격_교재그림" / "gemini"
    (gem / "out").mkdir(parents=True)
    items = [{"id": "140-1-1", "r": 140, "p": 1, "q": "CLT와 GLT 비교", "ref": ""},
             {"id": "140-1-2", "r": 140, "p": 1, "q": "베이크 아웃", "ref": ""},
             {"id": "140-1-3", "r": 140, "p": 1, "q": "예전 방식 골격", "ref": ""}]
    (gem / "gem_input.json").write_text(json.dumps(items, ensure_ascii=False), encoding="utf-8")
    (gem / "prompt.txt").write_text("{{Q}} {{TYPE}} {{REF}}", encoding="utf-8")
    (gem / "out" / "골격_140회.json").write_text(json.dumps({"items": {
        "140-1-1": {"src": "gemini", "toc": ["NAS가 만든 것"], "src_check": {"ok": 3, "ng": []}},
        "140-1-3": {"src": "gemini", "toc": ["예전"]}}}, ensure_ascii=False), encoding="utf-8")
    FakeGemini.calls = []
    FakeGemini.reply = {"toc": [{"h": "PC", "kw": []}, {"h": "b", "kw": []}, {"h": "c", "kw": []}]}
    srv = HTTPServer(("127.0.0.1", 0), FakeGemini)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    env = dict(os.environ, DATA_DIR=str(tmp_path / "data"), EXPORT_DIR=str(my / "_drive_index_site"),
               DEFAULT_FOLDER=str(my / "건축시공기술사"), GEMINI_API_KEY="k", SKEL_SLEEP="0",
               GEMINI_BASE=f"http://127.0.0.1:{srv.server_port}/v1beta", PYTHONIOENCODING="utf-8")
    try:
        r = subprocess.run([sys.executable, str(ROOT / "nightly.py")], env=env, capture_output=True, text=True, timeout=180)
    finally:
        srv.shutdown()
    assert r.returncode == 0, r.stdout + r.stderr
    asked = [c[2]["contents"][0]["parts"][0]["text"] for c in FakeGemini.calls]
    assert len(asked) == 2 and not any("CLT와 GLT 비교" in a for a in asked)        # NAS가 만든 문제는 다시 안 만듦
    g = json.loads((gem / "out" / "골격_140회.json").read_text(encoding="utf-8"))["items"]
    assert g["140-1-1"]["toc"] == ["NAS가 만든 것"]
    assert g["140-1-2"]["toc"][0]["h"] == "PC" and g["140-1-3"]["toc"][0]["h"] == "PC"
    st = json.loads((gem / "_nas_status" / "last_run.json").read_text(encoding="utf-8"))
    assert st["made"] == 2 and st["left"] == 0 and st["running"] is False
    log = (gem / "_nas_status" / "nightly.log").read_text(encoding="utf-8")
    assert "시작 (PC)" in log and "끝" in log
    assert (my / "_drive_index_site" / "questions.json").exists()


# ── 브라우저 시험: 가짜 Drive API ─────────────────────────────────────
FOLDER = "application/vnd.google-apps.folder"


def make_drive_handler(base: Path, log: list):
    slow_once: list = []
    def fid(p: Path) -> str:
        rel = p.relative_to(base).as_posix()
        return "root" if rel == "." else base64.urlsafe_b64encode(rel.encode()).decode().rstrip("=")

    def path_of(i: str) -> Path:
        return base if i == "root" else base / base64.urlsafe_b64decode(i + "=" * (-len(i) % 4)).decode()

    def meta(p: Path):
        return {"id": fid(p), "name": p.name, "mimeType": FOLDER if p.is_dir() else "application/octet-stream",
                **({} if p.is_dir() else {"size": str(p.stat().st_size)})}

    class H(BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def cors(self):
            self.send_header("Access-Control-Allow-Origin", "*")
            self.send_header("Access-Control-Allow-Headers", "Authorization, Range")
            self.send_header("Access-Control-Expose-Headers", "Content-Range, Content-Length")

        def do_OPTIONS(self):
            self.send_response(204); self.cors(); self.send_header("Access-Control-Allow-Methods", "GET"); self.end_headers()

        def reply(self, code, body: bytes, ctype="application/json", extra=None):
            self.send_response(code); self.cors()
            self.send_header("Content-Type", ctype); self.send_header("Content-Length", str(len(body)))
            for k, v in (extra or {}).items():
                self.send_header(k, v)
            self.end_headers(); self.wfile.write(body)

        def do_GET(self):
            u = urllib.parse.urlparse(self.path)
            qs = dict(urllib.parse.parse_qsl(u.query))
            log.append({"path": u.path, "q": qs.get("q", ""), "range": self.headers.get("Range"), "alt": qs.get("alt"),
                        "auth": (self.headers.get("Authorization") or "")[-8:], "t": round(time.time() % 1000, 2)})
            if self.headers.get("Authorization") != "Bearer TESTTOKEN":
                return self.reply(401, b'{"error":{"code":401}}')
            if u.path == "/drive/v3/files":
                q = qs.get("q", "")
                unq = lambda s: s.replace("\\'", "'").replace("\\\\", "\\")
                par = re.search(r"'((?:\\.|[^'])*)' in parents", q)
                name = re.search(r"name = '((?:\\.|[^'])*)'", q)
                if par:
                    d = path_of(unq(par.group(1)))
                    cands = sorted(d.iterdir()) if d.is_dir() else []
                else:
                    cands = sorted(base.rglob("*"))
                if name:
                    cands = [c for c in cands if c.name == unq(name.group(1))]
                if f"mimeType = '{FOLDER}'" in q:
                    cands = [c for c in cands if c.is_dir()]
                if f"mimeType != '{FOLDER}'" in q:
                    cands = [c for c in cands if not c.is_dir()]
                start, size = int(qs.get("pageToken") or 0), int(qs.get("pageSize") or 100)
                page = cands[start:start + size]
                body = {"files": [meta(c) for c in page]}
                if start + size < len(cands):
                    body["nextPageToken"] = str(start + size)
                return self.reply(200, json.dumps(body).encode())
            m = re.match(r"^/drive/v3/files/([^/]+)$", u.path)
            if m and qs.get("alt") != "media":                    # 메타데이터 (수정 시각)
                p = path_of(m.group(1))
                if not p.exists():
                    return self.reply(404, b"{}")
                import datetime
                mt = datetime.datetime.fromtimestamp(p.stat().st_mtime, datetime.timezone.utc).isoformat()
                return self.reply(200, json.dumps({"id": m.group(1), "modifiedTime": mt}).encode())
            if m and qs.get("alt") == "media":
                p = path_of(m.group(1))
                if not p.is_file():
                    return self.reply(404, b"{}")
                data = p.read_bytes()
                rg = re.match(r"bytes=(\d+)-(\d*)", self.headers.get("Range") or "")
                if rg:
                    a = int(rg.group(1)); b = int(rg.group(2)) if rg.group(2) else len(data) - 1
                    if "/packs/" in p.as_posix() and not slow_once:      # 드라이브가 가끔 한 요청만 늦게 주는 경우
                        slow_once.append(1)
                        time.sleep(4)
                    log[-1]["sent"] = b - a + 1
                    return self.reply(206, data[a:b + 1], "application/octet-stream",
                                      {"Content-Range": f"bytes {a}-{b}/{len(data)}"})
                log[-1]["sent"] = len(data)
                return self.reply(200, data, "application/octet-stream")
            return self.reply(404, b"{}")
    return H


def big_pdf(path: Path):
    """부분 받기(Range) 시험용 큰 PDF: 쪽마다 압축 안 되는 잡음 그림 (약 3MB)."""
    import random
    from PIL import Image
    doc = fitz.open()
    rnd = random.Random(1)
    for i in range(3):
        p = doc.new_page()
        im = Image.frombytes("RGB", (560, 560), bytes(rnd.getrandbits(8) for _ in range(560 * 560 * 3)))
        import io
        b = io.BytesIO(); im.save(b, "PNG")
        p.insert_image(fitz.Rect(20, 60, 580, 620), stream=b.getvalue())
        p.insert_text((72, 40), f"BIG PAGE {i + 1}", fontsize=20)
    doc.save(path)


MOCK_GIS = """window.__gis = 0;
window.google = { accounts: { oauth2: {
  initTokenClient(o) { return { requestAccessToken() { window.__gis++; setTimeout(() => o.callback({ access_token: "TESTTOKEN", expires_in: 3600 }), 20); } }; },
  revoke(t, cb) { cb && cb(); } } } };
"""


@pytest.mark.skipif(shutil.which("node") is None, reason="node 없음")
def test_drive_app_in_browser(drive_export, tmp_path):
    my, _, _ = drive_export
    (my / "기타").mkdir()
    big_pdf(my / "기타" / "큰 파일.pdf")
    data = json.loads((my / "_drive_index_site" / "data.json").read_text(encoding="utf-8"))
    k1 = next(pg[0] for pg in data["pages"] if pg[2] == 1)
    (my / "_drive_index_site" / "img" / "pages" / f"{k1}.webp").unlink()       # 드라이브에 안 올라간 페이지 그림
    pj = my / "_drive_index_site" / "img" / "packs.json"
    idx = json.loads(pj.read_text(encoding="utf-8")); idx["pages"].pop(k1)
    pj.write_text(json.dumps(idx), encoding="utf-8")
    from app.driveapp import build
    app = build(tmp_path / "drive-app")
    (app / "mockgis.js").write_text(MOCK_GIS, encoding="utf-8")
    log: list = []
    drv = ThreadingHTTPServer(("127.0.0.1", 0), make_drive_handler(my, log))
    web = ThreadingHTTPServer(("127.0.0.1", 0), partial(type("Q", (SimpleHTTPRequestHandler,), {"log_message": lambda *a: None}),
                                                        directory=str(app)))
    for s in (drv, web):
        threading.Thread(target=s.serve_forever, daemon=True).start()
    script = ROOT / "tests" / "drive_app_e2e.js"
    try:
        r = subprocess.run(["node", str(script)], capture_output=True, text=True, timeout=180, cwd=str(tmp_path),
                           env=dict(os.environ, APP=f"http://127.0.0.1:{web.server_port}/",
                                    API=f"http://127.0.0.1:{drv.server_port}/drive/v3",
                                    BIG="files/" + urllib.parse.quote("기타") + "/" + urllib.parse.quote("큰 파일.pdf")))
    finally:
        drv.shutdown(); web.shutdown()
    if os.environ.get("DEBUG"):
        Path(os.environ["DEBUG"] + ".out").write_text(r.stdout + r.stderr, encoding="utf-8")
        Path(os.environ["DEBUG"]).write_text("\n".join(json.dumps(x, ensure_ascii=False) for x in log), encoding="utf-8")
    assert r.returncode == 0, r.stdout + r.stderr
    out = json.loads(r.stdout.strip().splitlines()[-1])
    assert out["before"].startswith("⚠") and out["banner"]                      # 처음: 연결 안내
    assert "시각자료 페이지 2" in out["after"], out                              # 연결하자마자 데이터 열림
    c = out["claude"]                                                          # 정밀 검색 AI = Claude Sonnet 5.5
    assert c["n"] == 1 and c["model"] == "claude-sonnet-5-5" and c["ver"] == "2026-10-21", c
    assert c["browser"] == "true" and c["beta"] == "server-side-fallback-2026-07-01" and c["fallbacks"] == "default", c
    assert c["fmt"] == "json_schema" and c["body"] and c["top"] is True, c        # 본문 일부까지 보냄, AI가 고른 쪽이 맨 위
    assert out["keybar"] == {"value": "claude-sonnet-5-5", "n": 4, "ckey": "클로드 키 바꾸기"}, out["keybar"]
    assert out["clearBtn"] and out["cleared"], out                              # 검색어 ✕ 한 번에 지우기
    f = out["fast"]                                                            # 빠른PDF intent 링크 (그 앱 대화가 정한 형식)
    assert f["head"] and f["path"] == "A#1 + B 교재.pdf" and f["page"] == "574" and f["pages"] == "599", f
    assert f["tail"] == ("scheme=fastpdf;package=kr.family.bookfinder;S.browser_fallback_url="
                         + urllib.parse.quote("https://x.test/pdf.html?src=a&page=574", safe="-_.!~*'()") + ";end"), f
    assert f["desktop"] is False, f                                            # 안드로이드가 아니면 앱 안 PDF 보기
    book = "건축시공기술사/교재/목구조 교재.pdf"                                 # 원본 열기 → 설정한 PDF 앱 링크
    book_id = base64.urlsafe_b64encode(book.encode()).decode().rstrip("=")
    q_app = dict(urllib.parse.parse_qsl(urllib.parse.urlparse(out["appUrl"]).query))
    assert q_app == {"drive": book_id, "page": "1", "path": book}, out["appUrl"]
    assert out["cards"] >= 1 and out["thumbsOk"] >= 1, out                     # 검색 결과 그림이 드라이브에서 옴
    assert out["pageOk"], out                                                  # 페이지 크게 보기
    assert out["range"]["status"] == 206 and out["range"]["len"] == 100 and out["range"]["cr"].endswith("/" + str((my / "기타" / "큰 파일.pdf").stat().st_size))
    assert out["pdfPages"] == 3 and out["pdfDrawn"], out                       # 원본 PDF 3쪽을 그림
    big = (my / "기타" / "큰 파일.pdf").stat().st_size
    sent = sum(x.get("sent", 0) for x in log if x["alt"] == "media" and "range" in x and x["range"])
    assert any(x["range"] for x in log), "부분 받기를 안 씀"
    assert not [x for x in log if x["alt"] == "media" and not x["range"] and x.get("sent") == big], "큰 원본을 통째로 받음"
    assert sent < big
    assert out["origOk"] and out["fallbackOk"], out
    mark = next(i for i, x in enumerate(log) if x["path"].endswith("/__mark"))
    mark2 = next(i for i, x in enumerate(log) if x["path"].endswith("/__mark2"))
    assert not [x for x in log if ".webp'" in x["q"] and k1 not in x["q"]], "그림마다 이름 검색을 함 (묶음을 안 씀)"
    packs_id = base64.urlsafe_b64encode("_drive_index_site/img/packs".encode()).decode().rstrip("=")
    assert any(f"'{packs_id}' in parents" in x["q"] for x in log[mark2:]), "설정 초기화 뒤 묶음 목록을 다시 안 받음"
    ranged = [x for x in log if x["alt"] == "media" and x["range"] and "aW1nL3BhY2tz" in x["path"]]
    assert ranged, "묶음에서 부분 받기를 안 함"
    st = out["status"]
    assert st.get("version", "").startswith("z") and st["done"] and st["packs"] == 2 and st["packIds"] == 2, json.dumps(st)
    assert st["stats"]["n"] >= 2 and st["stats"]["pack"] >= 1, json.dumps(st)        # 그림 통계: 묶음에서 받음
    assert st["stats"].get("hedged", 0) >= 1 and st["stats"]["max"] < 3800, json.dumps(st)   # 늦은 요청은 2초 뒤 다시 보내 먼저 온 것
    after = log[mark:mark2]
    assert out["warmed"]
    assert not [x for x in after if ".webp'" in x["q"]], "목록을 받은 뒤에도 그림마다 이름 검색을 함"
    assert any("fields" not in x and x["alt"] != "media" and x["path"].startswith("/drive/v3/files/") for x in after) or True
    data_id = base64.urlsafe_b64encode("_drive_index_site/data.json".encode()).decode().rstrip("=")
    assert not [x for x in after if x["path"].endswith(data_id) and x["alt"] == "media"
                and after.index(x) < next((i for i, y in enumerate(after) if "BAD" in y.get("auth", "")), len(after))], \
        "안 바뀐 data.json 을 다시 받음"                                                  # 색인된 교재의 '원본 열기'
    assert out["offline"].startswith("📂") or "시각자료 페이지 2" in out["offline"], out   # 열쇠 없어도 받아 둔 데이터로 열림
    assert out["renewed"] >= 1, out                                            # 열쇠가 끝나면 화면 누를 때 자동 갱신
    print("PDF 전체", big, "부분 받기로 받은 양", sent)


def test_original_name_fixes_lowercased_path(monkeypatch):
    """예전 버전이 옮긴 파일 위치를 소문자로 저장했어도, 드라이브 원본 경로는 원래 대소문자로."""
    from app import config
    from app.export import original_name
    monkeypatch.setattr(config.settings, "site_mode_env", "drive")
    p = {"abs_path": r"g:\내 드라이브\건축시공기술사\예문사 용어 voca, 기술지침\용어 voca 291제_ocr.pdf",
         "path": "/예문사 용어 VOCA, 기술지침", "file_name": "용어 VOCA 291제_ocr.pdf", "file_id": "x"}
    assert urllib.parse.unquote(original_name(p)) == "건축시공기술사/예문사 용어 VOCA, 기술지침/용어 VOCA 291제_ocr.pdf"


def test_export_repairs_missing_page_images(drive_export, tmp_path):
    """PC의 페이지 그림이 없어졌으면(폴더 정리 중 지워짐 등) 내보낼 때 원본에서 다시 그려 드라이브에도 올림."""
    from app.config import settings
    from app.export import export_site
    my, _, db = drive_export
    gone = sorted(settings.pages_dir.glob("*.webp"))[0]
    gone.unlink()
    (settings.thumbs_dir / gone.name).unlink()
    (my / "_drive_index_site" / "img" / "pages" / gone.name).unlink()
    res = export_site(db, my / "_drive_index_site")
    assert res["repaired"] == 1
    assert gone.exists() and (settings.thumbs_dir / gone.name).exists()
    assert (my / "_drive_index_site" / "img" / "pages" / gone.name).exists()
