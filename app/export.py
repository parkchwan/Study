"""보기 전용 정적 사이트 내보내기.

결과물(index.html + data.json + img/)은 웹 서버만 있으면 열립니다.
Python·Docker가 안 되는 NAS(예: Synology DS216play)의 Web Station에 두고
휴대폰/태블릿에서 24시간 볼 수 있습니다. 검색은 브라우저에서 처리합니다.
"""
from __future__ import annotations

import json
import shutil
import time
from pathlib import Path

from .config import drive_rel, settings
from .db import DB

STATIC = Path(__file__).parent / "static"


def _sync_dir(src: Path, dst: Path, keep: set[str]) -> None:
    """바뀐 이미지만 복사하고, 더 이상 없는 이미지는 삭제 (NAS 전송량 최소화)."""
    dst.mkdir(parents=True, exist_ok=True)
    for name in keep:
        s, d = src / name, dst / name
        if not s.exists():
            continue
        ss = s.stat()
        if d.exists():
            ds = d.stat()
            if ds.st_size == ss.st_size and ds.st_mtime >= ss.st_mtime - 2:   # 같은 파일 → 복사 생략
                continue
        shutil.copy2(s, d)
    for d in dst.glob("*.webp"):
        if d.name not in keep:
            d.unlink()


ORIGINAL_EXTS = {".pdf", ".png", ".jpg", ".jpeg", ".gif", ".webp", ".bmp"}


def original_name(p: dict) -> str:
    """'원본 열기'용 파일 이름 (내 PC 폴더로 색인한 PDF·이미지만).

    NAS 방식: files/ 아래 복사본 이름. 드라이브 방식: 구글 드라이브 '내 드라이브' 기준 경로(복사하지 않고
    태블릿이 원본을 직접 읽음, 글자마다 %인코딩)."""
    ap = p.get("abs_path")
    if not ap or Path(ap).suffix.lower() not in ORIGINAL_EXTS:
        return ""
    if settings.site_mode == "drive":
        from urllib.parse import quote
        rel = drive_rel(ap)
        if not rel:
            return ""
        parts = rel.split("/")
        # 예전 버전이 옮긴 파일 위치를 소문자로 저장한 경우 → 화면에 보이는 경로·파일 이름(원래 대소문자)으로 바로잡음
        tail = [x for x in str(p.get("path") or "").split("/") if x] + [p.get("file_name") or parts[-1]]
        if len(parts) >= len(tail) and [x.lower() for x in parts[-len(tail):]] == [x.lower() for x in tail]:
            parts = parts[:-len(tail)] + tail
        return "/".join(quote(x, safe="") for x in parts)
    if not settings.export_originals:
        return ""
    return f"{p['file_id']}{Path(ap).suffix.lower()}"


def _pdf_pages(path: str) -> int:
    try:
        import pymupdf
        with pymupdf.open(path) as d:
            return d.page_count
    except Exception:
        return 0


def fix_title(it: dict) -> dict:
    """손글씨 항목 제목이 워터마크·로고로 잘못 붙은 경우 → 받아 적은 내용 첫 줄로 바꿈."""
    from .vision import _JUNK
    title = str(it.get("title") or "")
    if it.get("kind") == "handwriting" and any(w in title.lower() for w in _JUNK):
        first = next((l.strip() for l in str(it.get("description") or "").splitlines() if l.strip()), "")
        it = dict(it, title=first[:40] or "손글씨 필기")
    return it


def build_payload(db: DB) -> tuple[dict, dict, list]:
    """(data, text, thesaurus): 화면이 쓰는 데이터. NAS 내보내기와 PC 화면이 같은 것을 씀."""
    from . import thesaurus
    from .vision import is_junk, looks_like_toc
    # 내보낼 때도 목차·색인·단순 목록·로고를 거름 → 파일을 다시 처리하기 전이라도 바로 반영
    concepts = db.concepts()     # ① AI가 정리한 페이지별 요약·개념·질문
    pages = []
    totals: dict[str, int] = {}
    for p in db.export_pages(with_text=True):
        # 예전에 저장된 '쪽수'는 색인된 쪽수였음 → 원본 PDF가 있으면 실제 전체 쪽수로 바로잡음
        ap = p.get("abs_path")
        if ap and ap.lower().endswith(".pdf"):
            if ap not in totals:
                totals[ap] = _pdf_pages(ap)
            p["page_count"] = totals[ap] or p["page_count"]
        toc = looks_like_toc(p.pop("text", ""))
        # 목차처럼 보이는 쪽은 그림 항목을 버리되, 손글씨와 '본문'(전체 쪽 저장)은 남김 → 책 전체를 넘겨 볼 수 있게
        items = [fix_title(it) for it in p["items"]
                 if not is_junk(it) and not (toc and it["kind"] not in ("handwriting", "text"))]
        if items:
            p["items"] = items
            pages.append(p)
    # 태블릿이 처음 받는 data.json은 최대한 작게: 파일 정보는 한 번만, 항목은 [종류, 제목, 짧은 설명]만.
    # 본문(OCR)·손글씨 전문·키워드는 text.json에 따로 → 화면을 먼저 띄운 뒤 받아서 검색/상세 표시
    files: list[list] = []
    fidx: dict[tuple, int] = {}
    cpages, texts = [], {}
    for p in pages:
        fk = (p["file_name"], p["path"], p["web_link"], p["page_count"], p["v"], original_name(p))
        if fk not in fidx:
            fidx[fk] = len(files)
            files.append(list(fk))
        cpages.append([p["page_key"], fidx[fk], p["page_no"],
                       [[it["kind"], it["title"] or "", (it["description"] or "")[:120], it["source"]]
                        for it in p["items"]]])
        c = concepts.get(p["page_key"]) or {}
        texts[p["page_key"]] = [p["t"], [[it["description"] or "", it["keywords"] or ""] for it in p["items"]],
                                c.get("summary", ""), c.get("concepts", []), c.get("questions", [])]
    data = {
        "meta": {"folder_name": db.get_meta("folder_name"), "v": 2, "site": settings.site_mode,
                 "ai": {"model": db.get_meta("gemini_model") or settings.gemini_model},
                 "exported_at": time.strftime("%Y-%m-%d %H:%M")},
        "files": files,      # [파일명, 경로, 링크, 총쪽수, 이미지버전, 원본파일이름(files/ 아래, 없으면 "")]
        "pages": cpages,     # [page_key, 파일번호, 쪽, [[종류, 제목, 짧은설명, 분석]]]
    }
    return data, texts, thesaurus.groups(db)


RECENT_ROUNDS = 21        # 최근 7년 ≈ 21회 (1년에 3회 시행)


def load_questions(path: Path | None = None) -> list[dict]:
    """기출문제 목록 [{id, r(회), p(교시), q(문제)}] — 최근 7년만. 파일이 없으면 빈 목록."""
    path = Path(path or settings.questions_path)
    try:
        items = json.loads(path.read_text(encoding="utf-8-sig"))
    except (OSError, ValueError):
        return []
    out = [{"id": str(it.get("id", "")), "r": int(it["r"]), "p": int(it.get("p") or 0), "q": str(it["q"]).strip()}
           for it in items if isinstance(it, dict) and it.get("q") and str(it.get("r", "")).isdigit()]
    if not out:
        return []
    newest = max(x["r"] for x in out)
    return [x for x in out if x["r"] > newest - RECENT_ROUNDS]


def _copy_viewer(out_dir: Path) -> None:
    """원본 PDF 보기 화면(pdf.html + pdf.js)을 함께 내보냄."""
    (out_dir / "pdfjs").mkdir(exist_ok=True)
    for rel in ("pdf.html", "pdfjs/pdf.min.js", "pdfjs/pdf.worker.min.js", "pdfjs/LICENSE",
                "manifest.webmanifest", "sw.js", "icon-192.png", "icon-512.png"):
        s, d = STATIC / rel, out_dir / rel
        if not d.exists() or d.stat().st_size != s.stat().st_size or rel in ("pdf.html", "sw.js", "manifest.webmanifest"):
            shutil.copyfile(s, d)


def _sync_originals(db: DB, dst: Path, keep: set[str]) -> None:
    """원본 파일을 NAS로 복사 (바뀐 것만). G: 드라이브 파일은 이때 내려받아짐."""
    dst.mkdir(parents=True, exist_ok=True)
    for name in sorted(keep):
        src = db.file_abs_path(Path(name).stem)
        if not src or not Path(src).exists():
            continue
        d, ss = dst / name, Path(src).stat()
        if d.exists() and d.stat().st_size == ss.st_size and d.stat().st_mtime >= ss.st_mtime - 2:
            continue
        tmp = dst / (name + ".part")
        shutil.copyfile(src, tmp)            # 복사 중 끊겨도 반쪽 파일이 원본 행세를 하지 않게
        tmp.replace(d)
    for d in dst.iterdir():
        if d.name not in keep:
            d.unlink()


def build_packs(img_dir: Path, keys: list[str]) -> dict:
    """드라이브 방식: 그림을 책마다 묶음 파일 2개(썸네일 t-…, 페이지 p-…)로 합쳐 img/packs/ 에 두고,
    그림마다 어느 묶음의 몇 번째 바이트에 있는지 img/packs.json 에 적음.

    태블릿은 묶음 수십 개만 찾아 두면 그림마다 그 부분만 바로 받음 (그림 2만여 개를 하나씩 찾지 않아 빠름).
    묶음 이름에 내용 표식이 들어 있어서, 바뀐 책의 묶음만 새로 쓰고 안 바뀐 책은 그대로 (드라이브가 다시 올리지 않음)."""
    import hashlib
    packs = img_dir / "packs"
    packs.mkdir(parents=True, exist_ok=True)
    stage = settings.data_dir / "stage"
    stage.mkdir(parents=True, exist_ok=True)
    by_file: dict[str, list[str]] = {}
    for k in keys:
        by_file.setdefault(k.rsplit("_", 1)[0], []).append(k)
    names: list[str] = []
    index: dict = {"v": 1, "packs": names, "thumbs": {}, "pages": {}}
    keep: set[str] = set()
    written = 0
    for fid, ks in sorted(by_file.items()):
        ks.sort(key=lambda k: int(k.rsplit("_", 1)[1]) if k.rsplit("_", 1)[1].isdigit() else 0)
        for kind, src_dir, prefix in (("thumbs", settings.thumbs_dir, "t"), ("pages", settings.pages_dir, "p")):
            files = [(k, src_dir / f"{k}.webp") for k in ks if (src_dir / f"{k}.webp").exists()]
            if not files:
                continue
            h = hashlib.md5()
            for k, f in files:
                st = f.stat()
                h.update(f"{k}:{st.st_size}:{int(st.st_mtime)}|".encode())
            name = f"{prefix}-{fid}-{h.hexdigest()[:10]}.bin"
            keep.add(name)
            pi = len(names)
            names.append(name)
            off = 0
            if not (packs / name).exists():
                tmp = stage / name
                with open(tmp, "wb") as out:
                    for k, f in files:
                        out.write(f.read_bytes())
                shutil.copyfile(tmp, packs / name)
                tmp.unlink()
                written += 1
            for k, f in files:
                n = f.stat().st_size
                index[kind][k] = [pi, off, n]
                off += n
    for old in packs.glob("*.bin"):
        if old.name not in keep:
            old.unlink()
    tmp = stage / "packs.json"
    tmp.write_text(json.dumps(index, separators=(",", ":")), encoding="utf-8")
    shutil.copyfile(tmp, img_dir / "packs.json")
    return {"packs": len(names), "written": written}


def repair_renders(db: DB, keys: set[str]) -> int:
    """페이지 그림(webp)이 없어진 쪽을 원본에서 다시 그림 (폴더 정리·옮기기 중에 지워진 경우 등). 만든 수 반환."""
    import logging
    from . import extract
    missing: dict[str, list[tuple[str, int]]] = {}
    for p in db.export_pages():
        k = p["page_key"]
        if k in keys and not (settings.pages_dir / f"{k}.webp").exists():
            ap = p.get("abs_path")
            if ap and Path(ap).exists():
                missing.setdefault(ap, []).append((k, p["page_no"]))
    made = 0
    for ap, todo in missing.items():
        try:
            if ap.lower().endswith(".pdf"):
                import pymupdf
                with pymupdf.open(ap) as d:
                    for k, n in todo:
                        if 1 <= n <= d.page_count:
                            png = d[n - 1].get_pixmap(dpi=settings.page_dpi).tobytes("png")
                            extract.save_renders(png, settings.pages_dir / f"{k}.webp",
                                                 settings.thumbs_dir / f"{k}.webp", settings.thumb_px)
                            made += 1
            else:
                for k, _n in todo:
                    extract.save_renders(Path(ap).read_bytes(), settings.pages_dir / f"{k}.webp",
                                         settings.thumbs_dir / f"{k}.webp", settings.thumb_px)
                    made += 1
        except Exception as e:          # 한 파일이 깨져도 나머지는 계속
            logging.warning("페이지 그림 다시 만들기 실패 %s: %s", ap, e)
    if made:
        logging.info("없어진 페이지 그림 %d쪽을 다시 만듦", made)
    return made


def export_site(db: DB, out_dir: Path, api_budget_s: float | None = None) -> dict:
    out_dir = Path(out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    from . import embed
    data, texts, thes = build_payload(db)
    pages = [{"page_key": p[0]} for p in data["pages"]]
    drive = settings.site_mode == "drive"
    # 임시 파일 → 다 쓴 뒤 교체 (보는 중에도 깨지지 않게). 드라이브 방식은 임시 파일을 PC 안에 두고 복사
    # (G: 에 .tmp 를 만들면 구글 드라이브가 그것까지 올리고, 이름 바꾸기가 업로드 뒤로 밀림)
    stage = settings.data_dir / "stage"

    def tmp_of(name: str) -> Path:
        if drive:
            stage.mkdir(parents=True, exist_ok=True)
            return stage / name
        return out_dir / (name + ".tmp")

    def commit(tmp: Path, name: str) -> None:
        if drive:
            shutil.copyfile(tmp, out_dir / name)
        else:
            tmp.replace(out_dir / name)
    stamp = time.strftime("%Y%m%d%H%M%S")
    data["meta"]["text"] = f"text.json?{stamp}"
    data["meta"]["thesaurus"] = f"thesaurus.json?{stamp}"
    blob = db.embedding_blob([p["page_key"] for p in pages], embed.DIM)
    if any(blob):
        # 페이지 순서대로 이어 붙인 의미 벡터. API 키는 넣지 않음 (태블릿에서 직접 입력)
        data["meta"]["embed"] = {"file": f"embeddings.bin?{stamp}", "dim": embed.DIM, "model": settings.embed_model}
        b = tmp_of("embeddings.bin")
        b.write_bytes(blob)
        commit(b, "embeddings.bin")
    dump = lambda o: json.dumps(o, ensure_ascii=False, separators=(",", ":"))
    for name, obj in (("text.json", texts), ("thesaurus.json", thes)):
        t = tmp_of(name)
        t.write_text(dump(obj), encoding="utf-8")
        commit(t, name)
    tmp = tmp_of("data.json")
    tmp.write_text(dump(data), encoding="utf-8")
    keep = {p["page_key"] + ".webp" for p in pages}
    if not drive:           # 드라이브 방식은 화면(앱)을 무료 호스팅에 따로 두고, 여기엔 데이터만 (원본도 복사 안 함)
        _copy_viewer(out_dir)
        if settings.export_originals:
            _sync_originals(db, out_dir / "files", {f[5] for f in data["files"] if f[5]})
    repaired = repair_renders(db, {p["page_key"] for p in pages})
    _sync_dir(settings.pages_dir, out_dir / "img" / "pages", keep)
    _sync_dir(settings.thumbs_dir, out_dir / "img" / "thumbs", keep)
    packs = build_packs(out_dir / "img", [p["page_key"] for p in pages]) if drive else None
    if not drive:
        html = (STATIC / "index.html").read_text(encoding="utf-8")
        html = html.replace("const STATIC_MODE = false;", "const STATIC_MODE = true;", 1)
        (out_dir / "index.html").write_text(html, encoding="utf-8")
    qs = load_questions()
    if qs:                                      # 첫 화면의 '오늘의 기출' (없으면 이전 파일 유지 — NAS가 매일 갱신)
        (out_dir / "questions.json").write_text(dump(qs), encoding="utf-8")
    commit(tmp, "data.json")                    # 마지막에 교체 → 보는 중에도 깨지지 않음
    res = {"dir": str(out_dir), "pages": len(pages), "site": settings.site_mode, "repaired": repaired, "packs": packs}
    if settings.api_export:                     # 학습 앱 연동 (검색 API·드라이브 내보내기·골격 생성용)
        from .apiexport import export_api
        res["api"] = export_api(db, out_dir, budget_s=api_budget_s)
    return res


if __name__ == "__main__":      # python -m app.export [폴더]
    import sys
    target = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(settings.export_dir)
    print(export_site(DB(settings.db_path), target))
