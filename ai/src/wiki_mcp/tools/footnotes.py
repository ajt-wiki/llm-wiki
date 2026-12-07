"""각주가 "원래 있던 것"인지 가르는 규칙 하나 (F1).

검사 보고서(`tools/lint.py`)와 반영 게이트(`wiki_api/session.py`)가 **같은 함수**를 쓴다.
둘이 따로 판정하면 에이전트에게는 "고칠 것"으로 보이는 각주를 게이트는 말없이 통과시키는
어긋남이 생기고, 에이전트는 기존 각주를 이번 문서로 다시 가리키게 고쳐 출처를 거짓으로
만든다 (실측: 25/25 각주가 엉뚱한 원본을 인용). 의존 방향은
`wiki_api → agent_runtime → wiki_mcp` 이므로 공용 규칙은 여기에 둔다.
"""

from __future__ import annotations

import re

from .references import UNVERIFIED_MARK

FOOTNOTE_DEF_RE = re.compile(r"^\[\^([^\]]+)\]:\s*(.+)$", re.MULTILINE)


def footnote_body(raw: str) -> str:
    """각주 정의에서 `[^라벨]:` 뒤의 근거 본문. 끝의 `UNVERIFIED_MARK` 는 뗀다 — 게이트가
    붙인 검토 표시이지 근거가 아니다."""
    return raw.strip().removesuffix(UNVERIFIED_MARK).rstrip()


def footnote_bodies(content: str) -> set[str]:
    return {footnote_body(raw) for _, raw in FOOTNOTE_DEF_RE.findall(content)}


def footnote_body_for(content: str, label: str) -> str | None:
    for fid, raw in FOOTNOTE_DEF_RE.findall(content):
        if fid == label:
            return footnote_body(raw)
    return None


async def _absorbed_into(fs, scope_id: str, address: str) -> list[str]:
    """이번 작업의 병합으로 `address` 에 흡수된 페이지 주소들.

    병합은 흡수된 페이지의 작업 층 묘비에 `mergedInto` 를 남기고(`tools/write.py.merge`)
    `pending_changes` 가 그것을 `merge` 변경으로 낸다. 그것을 읽을 수 없는 저장소면 빈 목록이다.
    """
    pending_changes = getattr(fs, "pending_changes", None)
    if pending_changes is None:
        return []
    return [c["address"] for c in await pending_changes(scope_id)
            if c.get("type") == "merge" and c.get("mergedInto") == address]


async def live_origin_contents(fs, scope_id: str, address: str) -> list[str]:
    """이 페이지의 실행 전 본문들 — 그 페이지 자신과 이번 병합으로 흡수된 페이지들의 라이브 본문.

    `is_legacy_footnote` 와 `lint` 의 `stale-citation` 이 같은 대조 범위를 쓴다. 라이브 층을
    따로 읽을 수 없는 저장소(`live_content` 없음)면 빈 목록이다.
    """
    live_content = getattr(fs, "live_content", None)
    if live_content is None:
        return []
    contents = []
    for origin in (address, *await _absorbed_into(fs, scope_id, address)):
        text = await live_content(scope_id, origin)
        if text:
            contents.append(text)
    return contents


async def is_legacy_footnote(fs, scope_id: str, address: str, label: str | None) -> bool:
    """이 각주가 에이전트 실행 **전부터** 있던 근거인가.

    이름이 아니라 **나이**로 판정한다. 에이전트 쓰기는 작업 층으로만 가므로 라이브 층 행은
    실행 전 상태 그대로다. 같은 근거 본문이 라이브 본문에 있으면 그 각주는 처음 쓰일 때
    검증된 것이고 지금 원문이 없을 뿐이다.

    라벨은 비교하지 않는다 — 번호를 다시 매기면(`tidy_footnotes`, 에이전트의 재번호) 라벨이
    바뀌어도 근거는 같다. 대조하는 라이브 본문은 (a) 그 페이지 자신과 (b) 이번 작업의 병합으로
    그 페이지에 흡수된 페이지들이다 — 병합은 흡수된 페이지의 각주를 남는 페이지로 옮긴다.
    범위의 모든 라이브 페이지로 넓히지 않는다: 이번 작업과 무관한 페이지의 각주를 베껴 오면
    그 근거가 이 페이지의 문장을 뒷받침하는지 아무도 확인하지 않았다.

    새로 쓰거나 고친 근거는 라이브에 없으므로 legacy 가 아니다. 라이브 층을 따로 읽을 수
    없는 저장소(`live_content` 없음)에서는 판정할 근거가 없으므로 False 다.
    """
    if not label or getattr(fs, "live_content", None) is None:
        return False
    current = (await fs.get(scope_id, address) or {}).get("content") or ""
    body = footnote_body_for(current, label)
    if not body:
        return False
    return any(body in footnote_bodies(text)
               for text in await live_origin_contents(fs, scope_id, address))
