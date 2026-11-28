"""드라이브 방식 보기 앱(화면 파일만) 만들기 → 무료 호스팅(Netlify 등)에 폴더째 올림.

교재 내용은 하나도 들어 있지 않음. 태블릿이 로그인한 구글 계정으로 드라이브의 _drive_index_site 를 직접 읽음.
    python -m app.driveapp [출력폴더]      (기본: drive-app)
"""
from __future__ import annotations

import shutil
import sys
from pathlib import Path

STATIC = Path(__file__).parent / "static"
FILES = ("pdf.html", "pdfjs/pdf.min.js", "pdfjs/pdf.worker.min.js", "pdfjs/LICENSE", "manifest.webmanifest",
         "icon-192.png", "icon-512.png", "drive.js", "drive-sw.js")
README = """드라이브 방식 보기 앱 (화면 파일만 — 교재 내용 없음)

이 폴더를 통째로 무료 호스팅에 올리면 주소가 생깁니다 (예: https://○○○.netlify.app).
  Netlify: https://app.netlify.com/drop 에 이 폴더를 끌어다 놓기
그 주소를 구글 클라우드 OAuth 클라이언트의 '승인된 자바스크립트 원본'에 넣어야 로그인이 됩니다.
코드가 바뀌면 같은 사이트에 이 폴더를 다시 올리세요 (Netlify: Deploys → 끌어다 놓기).
"""


def build(out: Path) -> Path:
    out = Path(out)
    (out / "pdfjs").mkdir(parents=True, exist_ok=True)
    for rel in FILES:
        shutil.copyfile(STATIC / rel, out / rel)
    html = (STATIC / "index.html").read_text(encoding="utf-8")
    html = html.replace("const STATIC_MODE = false;", "const STATIC_MODE = true;", 1)
    html = html.replace("const DRIVE_MODE = false;", "const DRIVE_MODE = true;", 1)
    html = html.replace("<script>\nconst STATIC_MODE", '<script src="drive.js"></script>\n<script>\nconst STATIC_MODE', 1)
    assert 'src="drive.js"' in html and "DRIVE_MODE = true" in html
    (out / "index.html").write_text(html, encoding="utf-8")
    pdf = (STATIC / "pdf.html").read_text(encoding="utf-8")
    pdf = pdf.replace('<script src="pdfjs/pdf.min.js"></script>',
                      '<script src="pdfjs/pdf.min.js"></script>\n<script src="drive.js"></script>', 1)
    assert 'src="drive.js"' in pdf
    (out / "pdf.html").write_text(pdf, encoding="utf-8")
    sw = (STATIC / "sw.js").read_text(encoding="utf-8")
    (out / "sw.js").write_text(sw + '\n// 드라이브에서 데이터 받기\nimportScripts("drive-sw.js");\n', encoding="utf-8")
    (out / "README.txt").write_text(README, encoding="utf-8")
    return out


if __name__ == "__main__":
    print(build(Path(sys.argv[1] if len(sys.argv) > 1 else "drive-app")))
