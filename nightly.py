"""매일 밤 답안 골격 생성 — 드라이브 방식(NAS 없이 PC가 맡음).

윈도우 작업 스케줄러가 매일 01:00에 nightly.bat → 이 파일을 실행 (register_nightly.bat 으로 한 번 등록).
 - 입력·결과는 G: 드라이브의 gemini 폴더 (구글 드라이브 프로그램이 알아서 올리고 받음)
 - 교재 색인은 PC 안 data/api (색인·내보내기 때 만들어 둠)
 - 진행 상황·로그 끝부분은 gemini/_nas_status/ 에 (학습앱이 확인하는 곳, 이름은 예전 그대로)
NAS용 nas/skeleton.py 를 그대로 씀 (같은 코드, 같은 결과 형식).
"""
from __future__ import annotations

import os
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
os.chdir(HERE)
sys.path.insert(0, str(HERE))

from app.config import settings  # noqa: E402  (.env 를 읽음: GEMINI_API_KEY, EXPORT_DIR …)


class Tee:
    def __init__(self, *outs):
        self.outs = outs

    def write(self, s):
        for o in self.outs:
            try:
                o.write(s)
            except Exception:
                pass
        return len(s)

    def flush(self):
        for o in self.outs:
            try:
                o.flush()
            except Exception:
                pass


def keep_awake(on: bool) -> None:
    """작업 중에 PC가 다시 잠들지 않게 (작업 스케줄러가 절전에서 깨운 경우 2분 뒤 다시 잠듦)."""
    if os.name != "nt":
        return
    try:
        import ctypes
        ES_CONTINUOUS, ES_SYSTEM_REQUIRED = 0x80000000, 0x00000001
        ctypes.windll.kernel32.SetThreadExecutionState(ES_CONTINUOUS | (ES_SYSTEM_REQUIRED if on else 0))
    except Exception:
        pass


def main() -> int:
    work = settings.data_dir / "skeleton"
    work.mkdir(parents=True, exist_ok=True)
    skel_dir = settings.questions_path.parent            # G:\내 드라이브\건축시공기술사\_답안골격_교재그림\gemini
    env = {
        "SKEL_WORK": str(work.resolve()),
        "SKEL_DIR": str(skel_dir),
        "SKEL_API_DIR": str(settings.api_dir.resolve()),
        "DRIVE_INDEX_DIR": str(settings.export_dir or settings.data_dir),
        "SKEL_QUESTIONS_OUT": str(Path(settings.export_dir or settings.data_dir) / "questions.json"),
        "API_PORT": os.environ.get("SKEL_API_PORT", "1"),    # 검색 API 서버 없음 → 색인 파일을 직접 읽음
    }
    os.environ.update(env)
    os.environ.setdefault("SKEL_MAX", "100")

    log_path = work / "nightly.log"
    try:                                                   # 로그는 끝부분 3000줄만 남김
        lines = log_path.read_text(encoding="utf-8", errors="replace").splitlines(True)[-3000:]
        log_path.write_text("".join(lines), encoding="utf-8")
    except OSError:
        pass
    logf = open(log_path, "a", encoding="utf-8")
    sys.stdout = sys.stderr = Tee(sys.__stdout__, logf)
    print("===== %s 시작 (PC) =====" % time.strftime("%Y-%m-%d %H:%M"), flush=True)
    keep_awake(True)
    try:
        # 절전에서 막 깨어났을 때는 구글 드라이브(G:)가 아직 안 붙었을 수 있음 → 최대 10분 기다림
        for _ in range(60):
            if (skel_dir / "gem_input.json").exists():
                break
            if _ == 0:
                print("구글 드라이브(G:)가 준비되기를 기다리는 중…", flush=True)
            time.sleep(10)
        if not (skel_dir / "gem_input.json").exists():
            print("드라이브 gemini 폴더를 찾을 수 없습니다: %s\n"
                  " → 구글 드라이브 프로그램이 켜져 있는지, .env 의 DEFAULT_FOLDER 가 맞는지 확인" % skel_dir, flush=True)
            return 1
        if not (settings.api_dir / "pages.jsonl").exists():
            print("교재 색인이 없습니다: %s\\pages.jsonl → start.bat 에서 '내보내기'를 한 번 누르세요" % settings.api_dir,
                  flush=True)
            return 1
        sys.path.insert(0, str(HERE / "nas"))
        import skeleton                                    # 위 환경 변수를 읽으므로 반드시 설정 뒤에 불러옴
        rc = skeleton.main() or 0
        skeleton.push_status()
        return rc
    finally:
        print("===== %s 끝 =====" % time.strftime("%H:%M"), flush=True)
        keep_awake(False)
        logf.close()


if __name__ == "__main__":
    sys.exit(main())
