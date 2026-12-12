"""평가 세트를 읽고, 답에 정답이 들어 있는지 판정하는 공용 함수.

정답의 기준은 원본 문서다(`dataset.json` 머리 설명). 판정은 결정적인 코드로만 한다 — LLM 채점은
여기 없다. 사람이 판정한 결과와 어긋나는 문항은 `review.md` 에 적고 이 규칙을 고친다.

검사(`uv run python experiments/eval/evalset.py`):
  1. 근거 문장이 원본에 글자 그대로 있는가 (굵게 표시와 줄바꿈·연속 공백은 무시)
  2. 정답(`must`)이 근거 문장 안에 있는가 — 계산해서 나오는 정답(`derived`)은 건너뛴다
  3. 개발용·판정용이 유형마다 고르게 나뉘었는가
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


def missing_groups(groups: list[list[str]], text: str) -> list[list[str]]:
    """`must` 묶음 중 답에 없는 것."""
    return [group for group in groups if not any(matches(alt, text) for alt in group)]


def present_groups(groups: list[list[str]], text: str) -> list[list[str]]:
    """`must_not` 묶음 중 답에 있는 것."""
    return [group for group in groups if any(matches(alt, text) for alt in group)]


def looks_like_refusal(text: str) -> bool:
    return any(marker in text for marker in REFUSAL_MARKERS)


def split_of(item: dict, items: list[dict]) -> str:
    """유형마다 id 순으로 셋째마다 판정용(test). 정해진 규칙이라 다시 계산해도 같다."""
    same = sorted(i["id"] for i in items if i["kind"] == item["kind"])
    return "test" if same.index(item["id"]) % 3 == 2 else "dev"


def resolve(groups: list[list[str]], values: dict[str, str]) -> list[list[str]]:
    """`{training.day}` 같은 자리를 실행 때 정해지는 값으로 바꾼다."""
    return [[values.get(alt.strip("{}"), alt) if alt.startswith("{") else alt for alt in group]
            for group in groups]


def check() -> int:
    data = load()
    items = data["items"]
    problems: list[str] = []
    ids = Counter(i["id"] for i in items)
    problems += [f"{i}: id 중복" for i, n in ids.items() if n > 1]
    texts: dict[str, str] = {}
    for item in items:
        quotes = []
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
            if _flat(ev["quote"]) not in texts.get(name, ""):
                problems.append(f"{item['id']}: 근거 문장이 {name} 에 없다 — {ev['quote'][:40]}")
            quotes.append(ev["quote"])
        # 주제어는 근거 문장보다 넓은 말일 수 있다(「반차」 절의 문장에 「반차」가 없다) — 근거 문서에서 본다.
        docs_text = " ".join(texts.get(e["doc"], "") for e in item.get("evidence", []) if "doc" in e)
        if item.get("anchor") and docs_text and not any(matches(a, docs_text)
                                                        for a in item["anchor"]):
            problems.append(f"{item['id']}: 주제어 {item['anchor']} 가 근거 문서에 없다")
        if item.get("followup_of") and item["followup_of"] not in ids:
            problems.append(f"{item['id']}: followup_of {item['followup_of']} 없음")
        if item.get("refuse"):
            continue
        if not item.get("must"):
            problems.append(f"{item['id']}: must 없음")
            continue
        problems += [f"{item['id']}: 정답어 「{alt}」는 부정 조각뿐이다 — 사실을 말하는 꼴로 쓴다"
                     for group in item["must"] for alt in group if alt in NEGATION_FRAGMENTS]
        # 일정이 근거인 문항은 정답 일부가 실행 때 만드는 일정에서 나온다 — 문서 근거만으로 검사하지 않는다.
        if item.get("derived") or not quotes or any("schedule" in e for e in item["evidence"]):
            continue
        for group in missing_groups([g for g in item["must"] if not g[0].startswith("{")],
                                    " ".join(quotes)):
            problems.append(f"{item['id']}: 정답 {group} 이 근거 문장에 없다")

    by_kind: dict[str, Counter] = defaultdict(Counter)
    for item in items:
        by_kind[item["kind"]][split_of(item, items)] += 1
    print(f"문항 {len(items)}개")
    for kind, counter in sorted(by_kind.items()):
        print(f"  {kind:14s} dev {counter['dev']:2d}  test {counter['test']:2d}")
    for problem in problems:
        print("문제:", problem)
    print("검사 통과" if not problems else f"문제 {len(problems)}건")
    return 1 if problems else 0


if __name__ == "__main__":
    raise SystemExit(check())
