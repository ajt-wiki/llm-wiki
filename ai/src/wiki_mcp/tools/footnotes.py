"""각주가 "원래 있던 것"인지 가르는 규칙 하나 (F1).

검사 보고서(`tools/lint.py`)와 반영 게이트(`wiki_api/session.py`)가 **같은 함수**를 쓴다.
둘이 따로 판정하면 에이전트에게는 "고칠 것"으로 보이는 각주를 게이트는 말없이 통과시키는
어긋남이 생기고, 에이전트는 기존 각주를 이번 문서로 다시 가리키게 고쳐 출처를 거짓으로
만든다 (실측: 25/25 각주가 엉뚱한 원본을 인용). 의존 방향은
`wiki_api → agent_runtime → wiki_mcp` 이므로 공용 규칙은 여기에 둔다.
"""

from __future__ import annotations

import re

FOOTNOTE_DEF_RE = re.compile(r"^\[\^([^\]]+)\]:\s*(.+)$", re.MULTILINE)


def footnote_definitions(content: str) -> set[str]:
    return {f"[^{fid}]: {raw.strip()}" for fid, raw in FOOTNOTE_DEF_RE.findall(content)}


def footnote_definition_line(content: str, label: str) -> str | None:
    for fid, raw in FOOTNOTE_DEF_RE.findall(content):
        if fid == label:
            return f"[^{fid}]: {raw.strip()}"
    return None


async def is_legacy_footnote(fs, scope_id: str, address: str, label: str | None) -> bool:
    """이 각주 정의가 에이전트 실행 **전부터** 그 페이지에 있었나.

    이름이 아니라 **나이**로 판정한다. 에이전트 쓰기는 작업 층으로만 가므로 라이브 층 행은
    실행 전 상태 그대로다. 같은 각주 정의 줄이 라이브 본문에 그대로 있으면 그 각주는 처음
    쓰일 때 검증된 것이고 지금 원문이 없을 뿐이다. 새로 쓰거나 고친 정의는 라이브에 없으므로
    legacy 가 아니다. 라이브 층을 따로 읽을 수 없는 저장소(`live_content` 없음)에서는
    판정할 근거가 없으므로 False 다.
    """
    live_content = getattr(fs, "live_content", None)
    if not label or live_content is None:
        return False
    current = (await fs.get(scope_id, address) or {}).get("content") or ""
    definition = footnote_definition_line(current, label)
    if not definition:
        return False
    live = await live_content(scope_id, address)
    return definition in footnote_definitions(live or "")
