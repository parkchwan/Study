"""환경 변수 기반 설정."""
from __future__ import annotations

import os
from dataclasses import dataclass, field
from pathlib import Path

from dotenv import load_dotenv

# 앱 폴더의 .env 를 읽음. 윈도우 환경 변수에 같은 이름이 남아 있어도 .env 가 이김
# (예전 NAS 주소가 환경 변수에 남아 .env 를 고쳐도 안 바뀌던 문제)
ENV_FILE = Path(__file__).resolve().parent.parent / ".env"
OS_EXPORT_DIR = os.environ.get("EXPORT_DIR")
load_dotenv(ENV_FILE if ENV_FILE.exists() else None, override=True)


def _int(name: str, default: int) -> int:
    try:
        return int(os.getenv(name, default))
    except ValueError:
        return default


DRIVE_ROOTS = ("내 드라이브", "My Drive")


def drive_rel(path) -> str | None:
    """'G:\\내 드라이브\\a\\b.pdf' → 'a/b.pdf' (구글 드라이브 '내 드라이브' 기준 경로). 드라이브 밖이면 None."""
    if not path:
        return None
    parts = [x for x in str(path).replace("\\", "/").split("/") if x]
    for i, x in enumerate(parts):
        if x in DRIVE_ROOTS:
            return "/".join(parts[i + 1:])
    return None


@dataclass
class Settings:
    data_dir: Path = field(default_factory=lambda: Path(os.getenv("DATA_DIR", "data")))
    page_dpi: int = field(default_factory=lambda: _int("PAGE_DPI", 110))
    thumb_px: int = 360
    # 보기 전용 사이트를 내보낼 폴더 (예: NAS의 web 공유폴더). 설정하면 색인 끝날 때 자동 내보내기
    export_dir: str = field(default_factory=lambda: os.getenv("EXPORT_DIR", ""))
    # 원본 PDF도 NAS로 복사 → 태블릿에서 '원본 열기'로 해당 쪽을 바로 봄 (처음 한 번은 용량만큼 복사 시간)
    export_originals: bool = field(default_factory=lambda: os.getenv("EXPORT_ORIGINALS", "on").lower() in ("on", "1", "true", "yes"))
    # 학습 앱 연동용 내보내기 (EXPORT_DIR/api: 페이지 1200px·그림 조각 800px·JSONL). off면 안 함
    api_export: bool = field(default_factory=lambda: os.getenv("API_EXPORT", "on").lower() in ("on", "1", "true", "yes"))
    # 보기 사이트를 어디서 여나: "nas"(NAS 웹 서버) | "drive"(태블릿이 구글 드라이브에서 직접 읽음) | ""(자동:
    # EXPORT_DIR이 '내 드라이브'/'My Drive' 안이면 drive)
    site_mode_env: str = field(default_factory=lambda: os.getenv("SITE_MODE", "").lower())
    # 드라이브 방식: 학습앱용 내보내기(책별 JSONL·그림 조각)를 둘 곳. 비우면 기본 폴더 아래 _drive_index_export
    learn_export_dir: str = field(default_factory=lambda: os.getenv("LEARN_EXPORT_DIR", ""))
    # 폴더 칸에 처음 채워 둘 기본 폴더 (화면에서 바꿀 수 있음)
    default_folder: str = field(default_factory=lambda: os.getenv("DEFAULT_FOLDER", r"G:\내 드라이브\건축시공기술사"))

    service_account_file: str = field(default_factory=lambda: os.getenv("GOOGLE_SERVICE_ACCOUNT_FILE", ""))
    oauth_client_file: str = field(default_factory=lambda: os.getenv("GOOGLE_OAUTH_CLIENT_FILE", ""))

    vision_provider: str = field(default_factory=lambda: os.getenv("VISION_PROVIDER", "auto").lower())
    gemini_api_key: str = field(default_factory=lambda: os.getenv("GEMINI_API_KEY", ""))
    gemini_model: str = field(default_factory=lambda: os.getenv("GEMINI_MODEL", "gemini-3.5-flash-lite"))
    openai_api_key: str = field(default_factory=lambda: os.getenv("OPENAI_API_KEY", ""))
    openai_model: str = field(default_factory=lambda: os.getenv("OPENAI_MODEL", "gpt-4.1-nano"))
    vision_max_calls: int = field(default_factory=lambda: _int("VISION_MAX_CALLS", 500))
    vision_image_px: int = field(default_factory=lambda: _int("VISION_IMAGE_PX", 768))
    # 동시에 AI로 보내는 페이지 수 (유료 등급이면 8까지 올리면 빨라짐, 무료 등급은 2~4 권장)
    vision_concurrency: int = field(default_factory=lambda: max(1, _int("VISION_CONCURRENCY", 3)))
    # 필기 인식: 손글씨를 받아 적어 검색 가능하게 함 (on/off). 켜면 이미지를 조금 더 크게 보냄
    handwriting: bool = field(default_factory=lambda: os.getenv("HANDWRITING", "on").lower() in ("on", "1", "true", "yes"))
    handwriting_image_px: int = field(default_factory=lambda: _int("HANDWRITING_IMAGE_PX", 1280))

    # 의미 검색 (뜻이 비슷한 페이지 찾기): on/off, 임베딩 모델
    semantic: bool = field(default_factory=lambda: os.getenv("SEMANTIC_SEARCH", "on").lower() in ("on", "1", "true", "yes"))
    embed_model: str = field(default_factory=lambda: os.getenv("EMBED_MODEL", "gemini-embedding-001"))
    # 임베딩 속도 제한 (AI Studio '비율 제한'의 한도보다 낮게): 분당 토큰·요청
    embed_tpm: int = field(default_factory=lambda: _int("EMBED_TPM", 700_000))
    embed_rpm: int = field(default_factory=lambda: _int("EMBED_RPM", 2_000))
    # ① 깊은 이해(페이지별 개념·요약·질문 정리): on/off, 시험용 최대 쪽수(0 = 전체)
    enrich: bool = field(default_factory=lambda: os.getenv("ENRICH", "on").lower() in ("on", "1", "true", "yes"))
    enrich_max_pages: int = field(default_factory=lambda: _int("ENRICH_MAX_PAGES", 0))

    # 그림이 없는 글 페이지까지 전부 저장할 폴더 이름 (쉼표로 여러 개). "*" = 모든 책의 모든 쪽 (기본)
    # 그림·표가 있는 쪽만 저장하려면 FULL_PAGE_DIRS=기출문제 및 서브노트 처럼 폴더만 적기
    full_page_dirs: list = field(default_factory=lambda: [x.strip() for x in os.getenv(
        "FULL_PAGE_DIRS", "*").split(",") if x.strip()])
    # 기출문제 목록(학습 앱의 gem_input.json). 비우면 기본 폴더 아래 _답안골격_교재그림/gemini/gem_input.json
    questions_file: str = field(default_factory=lambda: os.getenv("QUESTIONS_FILE", ""))

    @property
    def questions_path(self) -> Path:
        if self.questions_file:
            return Path(self.questions_file)
        return Path(self.default_folder) / "_답안골격_교재그림" / "gemini" / "gem_input.json"

    @property
    def site_mode(self) -> str:
        if self.site_mode_env in ("nas", "drive"):
            return self.site_mode_env
        return "drive" if drive_rel(self.export_dir) is not None else "nas"

    @property
    def api_dir(self) -> Path:
        """골격 생성·검색 API용 데이터(pages.jsonl·emb.bin·1200px 페이지). 드라이브 방식은 PC 안(data/api)."""
        return self.data_dir / "api" if self.site_mode == "drive" else Path(self.export_dir) / "api"

    @property
    def learn_dir(self) -> Path:
        """학습앱이 읽는 드라이브 '_drive_index_export' (NAS 방식은 api/export → NAS Cloud Sync가 올림)."""
        if self.site_mode != "drive":
            return self.api_dir / "export"
        return Path(self.learn_export_dir) if self.learn_export_dir else Path(self.default_folder) / "_drive_index_export"

    @property
    def ai_image_px(self) -> int:
        return max(self.vision_image_px, self.handwriting_image_px) if self.handwriting else self.vision_image_px

    @property
    def db_path(self) -> Path:
        return self.data_dir / "index.sqlite3"

    @property
    def pages_dir(self) -> Path:
        return self.data_dir / "pages"

    @property
    def thumbs_dir(self) -> Path:
        return self.data_dir / "thumbs"

    @property
    def cache_dir(self) -> Path:
        return self.data_dir / "files"

    def ensure_dirs(self) -> None:
        for d in (self.data_dir, self.pages_dir, self.thumbs_dir, self.cache_dir):
            d.mkdir(parents=True, exist_ok=True)


settings = Settings()
