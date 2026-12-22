"""평가 위키 판의 사실별 정답 위치(`wiki/v1/gold.json`).

형식: `{문항id: {사실번호(str): [{"wikiId": str, "section": str}]}}`. `section` 은 그 사실이 든 위키 절의
원문 그대로(`sections` 로 자른 단위). 위키에 없는 사실은 `[]`. 같은 내용이 여러 페이지에 있으면 모두 적는다.

    uv run --extra deepagents python experiments/eval/gold.py candidates --split dev [--out FILE]
    uv run --extra deepagents python experiments/eval/gold.py check
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
AI = HERE.parents[1]
sys.path.insert(0, str(AI / "src"))

from wiki_mcp.tools.lint import claim_numbers  # noqa: E402

WIKI = HERE / "wiki"
MAX_CANDIDATES = 5


def _body(content: str) -> str:
    """각주 정의 줄(`[^n]: …`)을 뺀 본문. 그 줄은 원문 인용이라 위키가 쓴 사실이 아니다."""
    return "\n".join(line for line in content.splitlines() if not line.lstrip().startswith("[^"))


_HEADING_RE = re.compile(r"^(#{1,6}) ")


def sections(content: str) -> list[str]:
    """제목 줄(`#`)로 나눈 절. 제목 줄은 그 절에 넣고, **상위 제목도 앞에 붙인다.**

    2026-12-11: `## 재택근무 시범 운영` 아래 `### 기본 조건` 의 「주 2일 한도」가 주제어(「재택」) 없는
    하위 절이라 「흩어짐」으로 셌다(D01·D05). 읽는 사람에게 하위 절은 상위 제목의 일부다."""
    parts = re.split(r"(?m)^(?=#{1,6} )", _body(content))
    out: list[str] = []
    stack: list[tuple[int, str]] = []
    for part in parts:
        if not part.strip():
            continue
        match = _HEADING_RE.match(part)
        if not match:
            out.append(part)
            continue
        level = len(match.group(1))
        stack = [(lvl, line) for lvl, line in stack if lvl < level]
        out.append("\n".join(line for _, line in stack) + ("\n" if stack else "") + part)
        stack.append((level, part.splitlines()[0]))
    return out


def _bigrams(text: str) -> set[str]:
    flat = re.sub(r"\s+", "", text.replace("**", ""))
    return {flat[i:i + 2] for i in range(len(flat) - 1)}


def candidates(fact: dict, evidence: list[dict], pages: dict[str, dict]) -> list[tuple[str, str]]:
    """근거 문장의 숫자·2글자 조각이 겹치는 절을 겹침 많은 순으로 최대 5개: [(wikiId, 절 원문)].

    숫자 겹침이 먼저, 같으면 2글자 조각 겹침. 사실의 근거 번호(`fact["evidence"]`)가 가리키는 문장만 쓰고,
    번호가 없으면 모든 문장을 쓴다. 일정 근거(`quote` 없음)는 건너뛴다."""
    refs = fact.get("evidence") or range(len(evidence))
    quotes = [evidence[r]["quote"] for r in refs if 0 <= r < len(evidence) and "quote" in evidence[r]]
    numbers = set().union(*(claim_numbers(q) for q in quotes)) if quotes else set()
    grams = set().union(*(_bigrams(q) for q in quotes)) if quotes else set()
    scored = []
    for order, (wid, page) in enumerate(pages.items()):
        for section in sections(page["content"]):
            n = len(numbers & claim_numbers(section))
            g = len(grams & _bigrams(section))
            if n or g:
                scored.append((-n, -g, order, wid, section))
    scored.sort(key=lambda t: t[:3])
    return [(wid, section) for _, _, _, wid, section in scored[:MAX_CANDIDATES]]


def load(version: str = "v1") -> dict:
    return json.loads((WIKI / version / "gold.json").read_text(encoding="utf-8"))


def snapshot(version: str = "v1") -> dict:
    return json.loads((WIKI / version / "wiki-snapshot.json").read_text(encoding="utf-8"))


def all_pages(snap: dict) -> dict[str, dict]:
    """공간별로 나뉜 스냅숏을 wikiId → {title, content} 하나로 합친다."""
    return {wid: page for scope in snap.values() for wid, page in scope.items()}


def answerable_in_wiki(item: dict, gold: dict) -> bool:
    """답할 수 있는 문항이고 모든 사실에 위치가 하나 이상 있으면 참. 사실이 없는 문항(일정만)은 참."""
    if not item.get("answerable"):
        return False
    entry = gold.get(item["id"])
    if entry is None:
        return False
    return all(entry.get(str(n)) for n in range(len(item.get("facts", []))))


def has_entry(item: dict, gold: dict) -> bool:
    """답할 수 있는 문항이면 `gold` 에 그 문항이 있고 사실 번호마다 칸(빈 목록 포함)이 있는가. 답할 수 없는 문항은 참.

    칸이 빠진 것은 「위키에 없음」(`[]`)과 다르다 — 정답 위치를 아직 안 적은 것이다. 빠진 채 채점하면 모른다고 한
    답이 「위키 기준 답할 수 없음 → 정확」으로 조용히 점수를 받는다(Task 6 검토)."""
    if not item.get("answerable"):
        return True
    entry = gold.get(item["id"])
    return entry is not None and all(str(n) in entry for n in range(len(item.get("facts", []))))


def coverage_problems(items: list[dict], gold: dict) -> list[tuple[str, str]]:
    """답할 수 있는 문항 중 정답 위치가 빠진 것: [(split, 문제 문장)]."""
    return [(item.get("split", "?"), f"{item['id']}: 정답 위치(gold.json)가 없거나 사실 번호 칸이 빠졌다")
            for item in items if not has_entry(item, gold)]


def check(gold: dict, snapshot: dict) -> list[str]:
    """적힌 `section` 이 그 페이지를 `sections` 로 자른 단위 하나와 똑같은지. 본문의 일부(짧은 조각)는 받지 않는다
    — 채점기의 ③추리기 판정이 절 단위 대조라, 조각이 적히면 아무 글에나 걸린다."""
    pages = all_pages(snapshot)
    problems = []
    for item_id, facts in gold.items():
        for number, locations in facts.items():
            for loc in locations:
                page = pages.get(loc.get("wikiId"))
                section = loc.get("section", "")
                if page is None:
                    problems.append(f"{item_id}/{number}: 위키 {loc.get('wikiId')!r} 가 스냅숏에 없다")
                elif not section.strip():
                    problems.append(f"{item_id}/{number}: 절이 비었다")
                elif section not in sections(page["content"]):
                    problems.append(f"{item_id}/{number}: 위키 {loc['wikiId']} 의 절 단위가 아니다 — {section[:30]!r}")
    return problems


def candidate_rows(items: list[dict], pages: dict[str, dict]) -> list[dict]:
    """답할 수 있는 문항의 사실마다, 주석자가 읽을 수 있게 스스로 설명되는 후보 묶음."""
    rows = []
    for item in items:
        if not item.get("answerable"):
            continue
        evidence = item.get("evidence", [])
        facts = {}
        for n, fact in enumerate(item.get("facts", [])):
            facts[str(n)] = {
                "fact": fact["text"],
                "evidence_quotes": [{k: v for k, v in evidence[r].items() if k in ("wikiId", "quote")}
                                    for r in fact.get("evidence", []) if "quote" in evidence[r]],
                "candidates": [{"wikiId": wid, "title": pages[wid]["title"], "section": section}
                               for wid, section in candidates(fact, evidence, pages)],
            }
        rows.append({"id": item["id"], "question": item["question"], "facts": facts})
    return rows


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    cand = sub.add_parser("candidates")
    cand.add_argument("--split", default="dev")
    cand.add_argument("--out")
    sub.add_parser("check")
    args = ap.parse_args(argv)
    if args.cmd == "candidates":
        if args.split == "test" and not args.out:
            print("판정용(test) 후보는 화면에 내지 않는다 — --out 파일로 저장하라", file=sys.stderr)
            return 2
        items = [i for i in json.loads((HERE / "dataset.json").read_text(encoding="utf-8"))["items"]
                 if i.get("split") == args.split]
        rows = candidate_rows(items, all_pages(snapshot()))
        text = json.dumps(rows, ensure_ascii=False, indent=2)
        facts = [f for r in rows for f in r["facts"].values()]
        print(f"문항 {len(rows)}개 · 사실 {len(facts)}개 · 후보 0개인 사실 {sum(not f['candidates'] for f in facts)}개",
              file=sys.stderr)
        if args.out:
            Path(args.out).write_text(text + "\n", encoding="utf-8")
        else:
            print(text)
        return 0
    gold = load()
    items = json.loads((HERE / "dataset.json").read_text(encoding="utf-8"))["items"]
    split_of = {i["id"]: i.get("split") for i in items}
    found = [(split_of.get(p.split("/", 1)[0]), p) for p in check(gold, snapshot())]
    found += coverage_problems(items, gold)
    # 판정용(test) 문항은 id·절 원문을 찍지 않고 수만 — 칸막이(정답 위치도 판정용 내용이다)
    for split, problem in found:
        if split != "test":
            print("문제:", problem)
    hidden = sum(split == "test" for split, _ in found)
    if hidden:
        print(f"문제: 판정용 문항 문제 {hidden}건(내용은 찍지 않는다)")
    print("검사 통과" if not found else f"문제 {len(found)}건")
    return 1 if found else 0


if __name__ == "__main__":
    raise SystemExit(main())
