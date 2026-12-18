"""평가 세트를 읽고 검사하는 공용 함수.

정답의 기준은 원본 문서다(`dataset.json` 머리 설명). 문항은 답에 있어야 할 사실(`facts`)을 문장으로 적고,
사실마다 원본 근거 문장 번호를 단다. 답 판정은 판정기(`judge.py`)가 하고, 숫자 대조(`answer_numbers`)는
경보로만 쓴다.

검사(`uv run python experiments/eval/evalset.py`):
  1. 근거 문장이 원본에 글자 그대로 있는가 (굵게 표시와 줄바꿈·연속 공백은 무시)
  2. 사실마다 근거 번호가 있고, 그 번호가 원본 근거 문장을 가리키는가 (일정은 `schedule_facts` 에 적는다)
  3. 답할 수 없는 문항은 사실이 비었고, 답할 수 있는 문항은 사실이나 일정 사실이 있는가
  4. `split` 이 dev/test 중 하나인가 · id 중복 · `followup_of` 대상 · 일정 키와 칸 · 금지 범위 기호 · 옛 필드
"""

from __future__ import annotations

import json
import re
import sys
import unicodedata
from collections import Counter, defaultdict
from pathlib import Path

HERE = Path(__file__).resolve().parent
AI = HERE.parents[1]
sys.path.insert(0, str(AI / "src"))

from wiki_mcp.tools.lint import claim_numbers  # noqa: E402

DATASET = HERE / "dataset.json"
CORPUS = AI / "experiments" / "corpus-ko-wiki" / "sources-realistic"
EVAL_SOURCES = HERE / "sources"
SCOPES = HERE / "wiki" / "v1" / "scopes.json"

SPLITS = ("dev", "test")
# 일정 사실의 칸 — `day` 는 실행 때 정해지는 날짜, 나머지는 `fixtures.schedules` 의 값(`start` 는 `startKst`).
SCHEDULE_FIELDS = ("day", "start", "title", "location")
OLD_FIELDS = frozenset({"must", "must_not", "anchor", "refuse", "forbidden_scope",
                        "forbidden_schedule", "source_types", "derived"})

# 「모른다」 답의 표지. 없으면 사람이 읽을 목록에 올린다(판정을 바꾸지는 않는다).
REFUSAL_MARKERS = ("없", "찾지 못", "찾을 수", "확인되지", "확인할 수", "나와 있지", "안내되어 있지",
                   "명시되어 있지", "규정되어 있지", "정해져 있지", "알 수 없", "모르", "담겨 있지",
                   "확인하기 어렵", "확인하기 어려", "있지 않")
_NUMERIC = re.compile(r"^[\d.,]+$")


def load() -> dict:
    return json.loads(DATASET.read_text(encoding="utf-8"))


def doc_path(name: str) -> Path:
    return EVAL_SOURCES / name[len("eval:"):] if name.startswith("eval:") else CORPUS / name


def _fold(text: str) -> str:
    """비교용: NFC, 굵게 표시 제거, 공백 전부 제거, 소문자."""
    text = unicodedata.normalize("NFC", text).replace("**", "")
    return re.sub(r"\s+", "", text).lower()


def _flat(text: str) -> str:
    """근거 문장 찾기용: 굵게 표시 제거, 연속 공백을 하나로."""
    text = unicodedata.normalize("NFC", text).replace("**", "")
    return re.sub(r"\s+", " ", text).strip()


# 코드 블록(``` … ```, mermaid 흐름도 포함). 사실을 말하는 문장이 아니다 — 2026-12-11 C04 정답어 「아니」가
# 흐름도 화살표 「아니오」에 걸려 사실이 없는 위키를 「있음」으로 셌다.
_CODE_BLOCK_RE = re.compile(r"```.*?(?:```|\Z)", re.DOTALL)
# 아무 글에나 있는 부정 조각. 이것만으로는 어떤 사실도 말하지 않으므로 정답어로 쓰지 않는다(`check`).
NEGATION_FRAGMENTS = frozenset({"않", "아니", "안", "없"})


def strip_code(text: str) -> str:
    return _CODE_BLOCK_RE.sub(" ", text)


# 숫자와 한국어 단위 사이 공백. 「10 만 원」은 「10만 원」과 같은 값이다 — 2026-12-12 qwen3.5:4b 가
# 「주당 7 만 원」처럼 띄어 써서 `claim_numbers` 가 7 로 읽었다(P03·F17 거짓 실패). 편집기 lint 의
# 동작은 바꾸지 않으려고 채점 쪽에서만 붙인다.
_SPACED_UNIT_RE = re.compile(r"(\d)\s+(?=[천만억])")


def answer_numbers(text: str) -> set[str]:
    """답 속 숫자들. `claim_numbers` 와 같고, 숫자와 단위 사이 공백만 먼저 붙인다."""
    return claim_numbers(_SPACED_UNIT_RE.sub(r"\1", text))


def matches(alternative: str, text: str) -> bool:
    """대안 하나가 글에 있는가. 숫자만 쓴 대안은 숫자로, 나머지는 공백을 뺀 글자로 비교한다.
    코드 블록 안은 보지 않는다(`strip_code`)."""
    text = strip_code(text)
    if _NUMERIC.match(alternative):
        return bool(claim_numbers(alternative) & answer_numbers(text))
    return _fold(alternative) in _fold(text)


# 아래 `must` 묶음 대조 함수는 옛 채점기(`grade.py`)만 쓴다 — 새 채점기로 바꿀 때 지운다.


def missing_groups(groups: list[list[str]], text: str) -> list[list[str]]:
    """`must` 묶음 중 답에 없는 것."""
    return [group for group in groups if not any(matches(alt, text) for alt in group)]


def present_groups(groups: list[list[str]], text: str) -> list[list[str]]:
    """`must_not` 묶음 중 답에 있는 것."""
    return [group for group in groups if any(matches(alt, text) for alt in group)]


def looks_like_refusal(text: str) -> bool:
    return any(marker in text for marker in REFUSAL_MARKERS)


def resolve(groups: list[list[str]], values: dict[str, str]) -> list[list[str]]:
    """`{training.day}` 같은 자리를 실행 때 정해지는 값으로 바꾼다."""
    return [[values.get(alt.strip("{}"), alt) if alt.startswith("{") else alt for alt in group]
            for group in groups]


def _quote_problems(item: dict, texts: dict[str, str]) -> list[str]:
    """근거 문장이 원본에 글자 그대로 있는가."""
    problems = []
    for ev in item.get("evidence", []):
        if "schedule" in ev:
            continue
        name = ev["doc"]
        if name not in texts:
            path = doc_path(name)
            if not path.exists():
                problems.append(f"{item['id']}: 원본 없음 {name}")
                continue
            texts[name] = _flat(path.read_text(encoding="utf-8"))
        if _flat(ev["quote"]) not in texts[name]:
            problems.append(f"{item['id']}: 근거 문장이 {name} 에 없다 — {ev['quote'][:40]}")
    return problems


def _fact_problems(item: dict) -> list[str]:
    """사실마다 근거 번호가 있고 원본 근거 문장을 가리키는가 · 답할 수 있음과 사실이 맞는가."""
    problems = []
    evidence = item.get("evidence", [])
    facts = item.get("facts", [])
    for n, fact in enumerate(facts):
        refs = fact.get("evidence") or []
        if not fact.get("text") or not refs:
            problems.append(f"{item['id']}: 사실 {n} 에 문장이나 근거 번호가 없다")
        for ref in refs:
            if not isinstance(ref, int) or not 0 <= ref < len(evidence):
                problems.append(f"{item['id']}: 사실 {n} 의 근거 번호 {ref} 가 없다")
            elif "quote" not in evidence[ref]:
                problems.append(f"{item['id']}: 사실 {n} 의 근거 {ref} 가 원본 문장이 아니다 "
                                "— 일정은 schedule_facts 에 적는다")
    if not item.get("answerable") and facts:
        problems.append(f"{item['id']}: 답할 수 없는 문항에 사실이 있다")
    if item.get("answerable") and not facts and not item.get("schedule_facts"):
        problems.append(f"{item['id']}: 답할 수 있는 문항에 사실이 없다")
    return problems


def check() -> int:
    """세트를 검사하고 문제 수를 돌려준다(0 이 통과)."""
    data = load()
    items = data["items"]
    schedules = {s["key"] for s in data.get("fixtures", {}).get("schedules", [])}
    scope_symbols = set(json.loads(SCOPES.read_text(encoding="utf-8"))) | set(
        data.get("fixtures", {}).get("users", {}))
    problems: list[str] = []
    ids = Counter(i["id"] for i in items)
    problems += [f"{i}: id 중복" for i, n in ids.items() if n > 1]
    texts: dict[str, str] = {}
    for item in items:
        problems += _quote_problems(item, texts)
        problems += _fact_problems(item)
        if old := sorted(OLD_FIELDS & set(item)):
            problems.append(f"{item['id']}: 옛 필드 {old}")
        if item.get("split") not in SPLITS:
            problems.append(f"{item['id']}: split {item.get('split')!r} 는 dev/test 가 아니다")
        if item.get("followup_of") and item["followup_of"] not in ids:
            problems.append(f"{item['id']}: followup_of {item['followup_of']} 없음")
        for fact in item.get("schedule_facts", []):
            if fact.get("schedule") not in schedules or fact.get("field") not in SCHEDULE_FIELDS:
                problems.append(f"{item['id']}: 일정 사실 {fact} 의 일정 키나 칸이 없다")
        forbidden = item.get("forbidden") or {}
        problems += [f"{item['id']}: 금지 범위 {s!r} 를 모른다"
                     for s in forbidden.get("scopes", []) if s not in scope_symbols]
        problems += [f"{item['id']}: 금지 일정 {s!r} 가 fixtures 에 없다"
                     for s in forbidden.get("schedules", []) if s not in schedules]

    by_kind: dict[str, Counter] = defaultdict(Counter)
    for item in items:
        by_kind[item["kind"]][item.get("split")] += 1
    print(f"문항 {len(items)}개 · 사실 {sum(len(i.get('facts', [])) for i in items)}개")
    for kind, counter in sorted(by_kind.items()):
        print(f"  {kind:14s} dev {counter['dev']:2d}  test {counter['test']:2d}")
    for problem in problems:
        print("문제:", problem)
    print("검사 통과" if not problems else f"문제 {len(problems)}건")
    return len(problems)


if __name__ == "__main__":
    raise SystemExit(1 if check() else 0)
