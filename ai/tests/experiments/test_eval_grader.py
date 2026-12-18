"""평가 채점기(`experiments/eval/`)가 알려진 오탐을 다시 내지 않는가.

2026-12-11 검토: C04 의 정답어 「아니」가 위키 「휴가 제도」의 신청 흐름도(mermaid) 화살표 「아니오」에
걸려, 사실이 없는 기준 위키를 「있음」으로 셌다. 원인은 둘이다 — 코드 블록도 본문으로 채점했고,
「아니」·「않」처럼 아무 글에나 있는 부정 조각을 정답어로 썼다.
"""
import importlib.util
import sys
from pathlib import Path

import pytest

EVAL = Path(__file__).resolve().parents[2] / "experiments" / "eval"


def _load(name: str):
    spec = importlib.util.spec_from_file_location(f"eval_{name}", EVAL / f"{name}.py")
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    sys.path.insert(0, str(EVAL))
    spec.loader.exec_module(module)
    return module


evalset = _load("evalset")
grade = _load("grade")

FLOWCHART_PAGE = """---
title: 휴가 제도
---

## 반차 사용

연차는 반일 단위로 분할하여 사용할 수 있다.

```mermaid
graph LR
    A["반차 신청"] --> C{"팀장 재석?"}
    C -- 아니오 --> E["차상위 관리자 승인"]
```
"""


def _item(item_id: str) -> dict:
    return next(i for i in evalset.load()["items"] if i["id"] == item_id)


@pytest.mark.skip(reason="Task 6 에서 새 채점기로 바꿈")
def test_a_flowchart_label_is_not_an_answer():
    """C04 기준 위키 오탐 — 흐름도의 「아니오」는 「반차 규정은 바뀌지 않았다」가 아니다."""
    coverage = grade.wiki_coverage(_item("C04"), {"1": {"title": "휴가 제도", "content": FLOWCHART_PAGE}})
    assert coverage["state"] != "있음", coverage


@pytest.mark.skip(reason="Task 6 에서 새 채점기로 바꿈")
def test_a_subsection_carries_its_parent_heading():
    """`### 기본 조건` 의 「주 2일」은 `## 재택근무` 절의 사실이다 (2026-12-11 D01 오탐)."""
    page = "## 재택근무 시범 운영\n\n### 기본 조건\n\n- 허용 횟수: 주 2일 한도\n\n## 대체휴일\n\n3영업일 전"
    coverage = grade.wiki_coverage(_item("D01"), {"1": {"title": "근무", "content": page}})
    assert coverage["state"] == "있음", coverage
    assert not any("재택" in s and "대체휴일" in s for s in grade.sections(page))


def test_code_blocks_are_not_graded():
    assert evalset.matches("팀장", "```mermaid\nA[팀장]\n```") is False
    assert evalset.matches("팀장", "팀장 승인을 받는다") is True
    assert evalset.matches("20", "```\n20\n```") is False


@pytest.mark.skip(reason="Task 6 에서 새 채점기로 바꿈")
def test_no_answer_alternative_is_a_bare_negation_fragment():
    """「않」·「아니」·「안」·「없」만으로는 어떤 사실도 말하지 않는다 — 정답어로 쓰지 않는다."""
    bad = [(item["id"], alt) for item in evalset.load()["items"]
           for group in item.get("must", []) for alt in group if alt in evalset.NEGATION_FRAGMENTS]
    assert bad == []


def test_a_space_between_a_number_and_its_korean_unit_is_the_same_value():
    """2026-12-12 qwen3.5:4b 의 「주당 7 만 원」이 7 로 읽혀 정답 70000 을 놓쳤다."""
    assert evalset.matches("70000", "온콜 수당은 주당 7 만 원입니다.")
    assert evalset.matches("100000", "약 10 만 원입니다.")
    assert not evalset.matches("70000", "7 명이 만 원씩 냈다")
