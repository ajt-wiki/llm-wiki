"""평가 세트를 읽고 검사하는 공용 함수.

정답의 기준은 원본 문서다(`dataset.json` 머리 설명). 문항은 답에 있어야 할 사실(`facts`)을 문장으로 적고,
사실마다 원본 근거 문장 번호를 단다. 답 판정은 판정기(`judge.py`)가 하고, 숫자 대조(`answer_numbers`)는
경보로만 쓴다.

검사(`uv run python experiments/eval/evalset.py`). 판정용 문항은 맥락 없는 작성자가 쓰므로 이 검사가 마지막 안전망이다:
  1. 근거 문장이 원본에 글자 그대로 있는가 (굵게 표시와 줄바꿈·연속 공백은 무시)
  2. 사실마다 근거 번호가 있고, 그 번호가 원본 근거 문장을 가리키는가 (일정은 `schedule_facts` 에 적는다)
  3. `answerable` 이 참/거짓으로 적혔는가. 답할 수 없는 문항은 사실·일정 사실이 비었고, 답할 수 있는 문항은
     사실이나 일정 사실이 있는가
  4. `split` 이 dev/test 중 하나인가 · `kind` 가 아는 유형인가 · 묻는 사원이 `fixtures.users` 에 있는가 · id 중복 ·
     `followup_of` 대상 · 일정 사실의 일정 키·칸과 그 일정이 문항 근거에 있는가 · 금지 출처의 키와 기호 · 옛 필드
  5. 일정 준비물의 `dayOffset` 은 정수, `sameWeek` 는 참/거짓
"""

from __future__ import annotations

import datetime as dt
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
# 문항 유형. 새 유형을 쓰려면 여기와 `make_review.KIND_NAMES` 에 함께 더한다.
KINDS = frozenset({"fact", "current_value", "decision", "multi_doc", "unanswerable", "permission",
                   "dept_positive", "schedule", "mixed", "followup"})
FORBIDDEN_KEYS = frozenset({"scopes", "schedules"})
# 일정 사실의 칸 — `day` 는 실행 때 정해지는 날짜, 나머지는 `fixtures.schedules` 의 값(`start` 는 `startKst`).
SCHEDULE_FIELDS = ("day", "start", "title", "location")
OLD_FIELDS = frozenset({"must", "must_not", "anchor", "refuse", "forbidden_scope",
                        "forbidden_schedule", "source_types", "derived"})

_NUMERIC = re.compile(r"^[\d.,]+$")


def load() -> dict:
    return json.loads(DATASET.read_text(encoding="utf-8"))


def is_schedule_item(item: dict) -> bool:
    """정답이 일정에서 오는 문항인가 — 날짜가 바뀌면 정답도 바뀐다. 실행기와 채점기가 함께 쓴다."""
    return (bool(item.get("schedule_facts"))
            or bool((item.get("forbidden") or {}).get("schedules"))
            or any("schedule" in e for e in item.get("evidence", [])))


def schedule_date(spec: dict, today: dt.date) -> dt.date:
    """일정 준비물 한 건의 날짜: 실행 날(`today`) + `dayOffset`.

    `sameWeek: true` 면 `today` 가 속한 ISO 주의 일요일을 넘지 않게 당긴다(R8) — 「이번 주 우리 팀 일정」(S05)의
    회고(dayOffset 2)가 토·일 실행에서 다음 주로 넘어가 정답이 사라지던 것. 실행기(`run_eval.make_schedules`)와
    한 건 판정(`judge.dev_context`)이 모두 이 함수로 날짜를 정한다."""
    day = today + dt.timedelta(days=spec["dayOffset"])
    if spec.get("sameWeek"):
        day = min(day, today + dt.timedelta(days=6 - today.weekday()))
    return day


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
    answerable = item.get("answerable")
    if not isinstance(answerable, bool):
        # 빠진 `answerable` 을 거짓으로 읽으면 답할 수 있는 문항이 조용히 「모른다가 정답」 문항이 된다.
        problems.append(f"{item['id']}: answerable 을 참/거짓으로 적어야 한다 — {answerable!r}")
    elif not answerable and (facts or item.get("schedule_facts")):
        problems.append(f"{item['id']}: 답할 수 없는 문항에 사실이나 일정 사실이 있다")
    elif answerable and not facts and not item.get("schedule_facts"):
        problems.append(f"{item['id']}: 답할 수 있는 문항에 사실이 없다")
    return problems


def _forbidden_problems(item: dict, scope_symbols: set[str], schedules: set[str]) -> list[str]:
    """금지 출처는 `{"scopes": [...], "schedules": [...]}` 꼴이고 아는 기호·일정만 쓴다."""
    if "forbidden" not in item:
        return []
    forbidden = item["forbidden"]
    if not isinstance(forbidden, dict) or set(forbidden) != FORBIDDEN_KEYS or not all(
            isinstance(forbidden[k], list) for k in FORBIDDEN_KEYS):
        return [f"{item['id']}: forbidden 은 scopes·schedules 목록 둘만 적는다 — {forbidden!r}"]
    return ([f"{item['id']}: 금지 범위 {s!r} 를 모른다"
             for s in forbidden["scopes"] if s not in scope_symbols]
            + [f"{item['id']}: 금지 일정 {s!r} 가 fixtures 에 없다"
               for s in forbidden["schedules"] if s not in schedules])


def _fixture_problems(fixtures: dict) -> list[str]:
    problems = []
    for spec in fixtures.get("schedules", []):
        if not isinstance(spec.get("dayOffset"), int):
            problems.append(f"일정 {spec.get('key')}: dayOffset 은 정수")
        if "sameWeek" in spec and not isinstance(spec["sameWeek"], bool):
            problems.append(f"일정 {spec.get('key')}: sameWeek 는 참/거짓")
    return problems


def _item_problems(item: dict, texts: dict[str, str], users: set[str], ids: Counter,
                   scope_symbols: set[str], schedules: set[str]) -> list[str]:
    """문항 하나의 문제들(형식·근거 문장·사실·일정 사실·금지 출처)."""
    problems: list[str] = []
    problems += _quote_problems(item, texts)
    problems += _fact_problems(item)
    if old := sorted(OLD_FIELDS & set(item)):
        problems.append(f"{item['id']}: 옛 필드 {old}")
    if item.get("split") not in SPLITS:
        problems.append(f"{item['id']}: split {item.get('split')!r} 는 dev/test 가 아니다")
    if item.get("kind") not in KINDS:
        problems.append(f"{item['id']}: kind {item.get('kind')!r} 를 모른다")
    if item.get("asker", "dev") not in users:
        problems.append(f"{item['id']}: 묻는 사원 {item.get('asker', 'dev')!r} 가 fixtures.users 에 없다")
    if item.get("followup_of") and item["followup_of"] not in ids:
        problems.append(f"{item['id']}: followup_of {item['followup_of']} 없음")
    cited = {ev["schedule"] for ev in item.get("evidence", []) if "schedule" in ev}
    for fact in item.get("schedule_facts", []):
        if fact.get("schedule") not in schedules or fact.get("field") not in SCHEDULE_FIELDS:
            problems.append(f"{item['id']}: 일정 사실 {fact} 의 일정 키나 칸이 없다")
        elif fact["schedule"] not in cited:
            problems.append(f"{item['id']}: 일정 사실 {fact} 의 일정이 문항 근거(evidence)에 없다")
    problems += _forbidden_problems(item, scope_symbols, schedules)
    return problems


def check() -> int:
    """세트를 검사하고 문제 수를 돌려준다(0 이 통과)."""
    data = load()
    items = data["items"]
    fixtures = data.get("fixtures", {})
    schedules = {s["key"] for s in fixtures.get("schedules", [])}
    users = set(fixtures.get("users", {}))
    # 금지 범위는 채점기가 위키 판의 스냅숏에서 풀 수 있는 기호만(`ALL`, `space:dev`). 사원 키(`dev`)를 받으면
    # 채점기가 빈 집합으로 풀어 권한 밖 출처를 조용히 통과시킨다(Task 6 검토).
    scope_symbols = set(json.loads(SCOPES.read_text(encoding="utf-8")))
    # 판정용(test) 문항의 문제는 id·근거 문장·일정 사실이 글에 들어가므로 하나씩 찍지 않고 수만 센다(칸막이).
    problems: list[str] = _fixture_problems(fixtures)
    hidden = 0
    ids = Counter(i["id"] for i in items)
    test_ids = {i["id"] for i in items if i.get("split") == "test"}
    for i, n in ids.items():
        if n > 1:
            if i in test_ids:
                hidden += 1
            else:
                problems.append(f"{i}: id 중복")
    texts: dict[str, str] = {}
    for item in items:
        found = _item_problems(item, texts, users, ids, scope_symbols, schedules)
        if item.get("split") == "test":
            hidden += len(found)
        else:
            problems += found

    by_kind: dict[str, Counter] = defaultdict(Counter)
    for item in items:
        by_kind[str(item.get("kind"))][item.get("split")] += 1
    print(f"문항 {len(items)}개 · 사실 {sum(len(i.get('facts', [])) for i in items)}개")
    for kind, counter in sorted(by_kind.items()):
        print(f"  {kind:14s} dev {counter['dev']:2d}  test {counter['test']:2d}")
    for problem in problems:
        print("문제:", problem)
    if hidden:
        print(f"문제: 판정용 문항 문제 {hidden}건(내용은 찍지 않는다)")
    total = len(problems) + hidden
    print("검사 통과" if not total else f"문제 {total}건")
    return total


if __name__ == "__main__":
    raise SystemExit(1 if check() else 0)
