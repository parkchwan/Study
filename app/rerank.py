"""③ AI 정밀 검색: 빠른 검색이 고른 상위 후보의 '정리된 요약'만 AI가 읽고 질문에 맞는 순서로 다시 정렬.

PC 화면은 이 서버가, 태블릿(NAS)은 브라우저가 자기 키로 같은 요청을 보냄 (index.html 참고).
"""
from __future__ import annotations

import httpx

from .config import settings
from .vision import gemini_json

SCHEMA = {"type": "OBJECT", "properties": {"order": {"type": "ARRAY", "items": {"type": "INTEGER"}}},
          "required": ["order"]}


PROMPT = ("건축시공기술사 수험 자료에서 사용자가 찾는 페이지를 고르는 일이다. "   # index.html 의 RR_PROMPT 와 같은 내용
          "후보마다 '파일명 쪽 | 요약 | 개념 | 그림·표 제목 | 본문 일부'가 있다. 질문의 뜻(문맥·의도)을 이해하고, "
          "그 주제를 직접 다루는 페이지(정의·원리·특징·시공 순서·유의사항·대책을 설명하거나, 그 주제의 그림·표가 있는 쪽)만 "
          "관련도가 높은 순서로 최대 15개 골라라. 낱말이 스쳐 지나가듯 나오거나 주제가 다른 페이지는 빼라. "
          "맞는 페이지가 없으면 빈 목록. JSON {\"order\":[번호...]}.")


def prompt(q: str, cands: list[str]) -> str:
    lines = "\n".join(f"[{i}] {c[:700]}" for i, c in enumerate(cands))
    return f"{PROMPT}\n질문: {q}\n후보:\n{lines}"


_good_model: dict = {}


def _alternatives(client: httpx.Client, first: str | None) -> list[str]:
    """한도·과부하 때 시도할 같은 계열 모델 (모델마다 한도가 따로라서)."""
    from .vision import _version, list_gemini_models
    out = [m for m in (_good_model.get("m"),) if m]
    try:
        names = [n.removeprefix("models/") for n in list_gemini_models(client)]
        import re
        fam = [n for n in names if re.match(r"^gemini-[\d.]+-flash(-lite)?(-latest|-\d+)?$", n)]
        # 정확도 우선: 일반 flash → (설정 모델) → lite
        out += sorted([n for n in fam if "lite" not in n], key=_version, reverse=True)
        out.append(first)
        out += sorted([n for n in fam if "lite" in n], key=_version, reverse=True)
    except Exception:
        out.append(first)
    return list(dict.fromkeys(m for m in out if m))[:4]


def rerank(q: str, cands: list[str], model: str | None = None) -> tuple[list[int], dict]:
    from .vision import ModelNotFound, QuotaError, ServerBusy
    with httpx.Client(timeout=30) as client:
        err: Exception | None = None
        for m in _alternatives(client, model) or [None]:
            try:
                data, usage = gemini_json(client, prompt(q, cands), SCHEMA, 1024, m)
                _good_model["m"] = m
                break
            except (QuotaError, ModelNotFound, ServerBusy) as e:   # 다음 모델로
                err = e
        else:
            raise err or RuntimeError("AI 정밀 검색 실패")
    seen, order = set(), []
    for i in data.get("order", []):
        if isinstance(i, int) and 0 <= i < len(cands) and i not in seen:
            seen.add(i)
            order.append(i)
    return order, usage
