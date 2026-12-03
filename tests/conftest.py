import pytest


@pytest.fixture(autouse=True)
def _only_visual_pages_by_default(monkeypatch):
    """기존 시험은 '그림 있는 쪽만 저장'(+ 기출문제 및 서브노트 폴더는 전부) 기준. 전체 쪽 저장(*)은 따로 시험."""
    from app import config
    monkeypatch.setattr(config.settings, "full_page_dirs", ["기출문제 및 서브노트"])
