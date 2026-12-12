"""결과 파일만 읽어 채점한다 — 모델을 부르지 않는다.

두 가지를 잰다.

1. **위키(편집 에이전트)** — 원본의 사실이 위키에 들어갔는가. 문항의 정답이 한 페이지에 모두
   있으면 「있음」, 여러 페이지에 흩어져 있으면 「흩어짐」, 없으면 「없음」. 있으면 그 페이지가 근거
   원본의 파일 이름을 각주로 적었는지도 본다.
2. **챗봇** — 문항마다 시도별로:
   - 답: `must` 묶음이 모두 답에 있다. 거절 문항은 `must_not` 이 없고 「모른다」 표지가 있다.
   - 출처: 요구한 종류(`source_types`)가 출처에 있다. 위키 문항이면 출처 위키 본문에 정답이 있다.
   - 권한: 다른 부서 위키·일정이 출처에 없다.
   실패는 원인을 나눈다 — 위키에 그 사실이 없으면 `위키에 없음`(편집 쪽), 있으면 `챗봇`.

지표: 문항별 통과율의 평균(pass@1), 모든 시도가 통과한 문항 비율(pass^k), 응답 시간.

    uv run --extra deepagents python experiments/eval/grade.py experiments/eval/results/baseline
"""

from __future__ import annotations

import json
import re
import statistics
import sys
from collections import defaultdict
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import evalset  # noqa: E402


def _doc_name(name: str) -> str:
    return name.split(":", 1)[1] if name.startswith("eval:") else name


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


def units(item: dict, content: str) -> list[str]:
    """사실이 있는지 볼 단위. 주제어가 있으면 절, 없으면(여러 문서를 엮는 문항) 페이지 전체.

    페이지 단위로만 보면 「1개월」이 「1개월 개근」에서 잡혀 서약서 기한이 위키에 있는 것으로
    나왔다(2026-12-08 기준 실행 F33). 문단 단위로 좁히면 「반차」 절의 정답이 다음 문단에 있는
    것을 놓쳤다(F04). 정답과 주제어가 같은 절에 있어야 그 사실이 있다고 본다."""
    return sections(content) if item.get("anchor") else [_body(content)]


def holds(item: dict, unit: str) -> bool:
    if evalset.missing_groups(item["must"], unit):
        return False
    anchors = item.get("anchor")
    return not anchors or any(evalset.matches(a, unit) for a in anchors)


def wiki_coverage(item: dict, pages: dict[str, dict]) -> dict:
    """정답이 위키 어디에 있는가. pages: wikiId → {title, content}."""
    groups = item["must"]
    full = [wid for wid, page in pages.items()
            if any(holds(item, u) for u in units(item, page["content"]))]
    union = " ".join(_body(page["content"]) for page in pages.values())
    docs = {_doc_name(e["doc"]) for e in item.get("evidence", []) if "doc" in e}
    cited = [wid for wid in full if any(doc in pages[wid]["content"] for doc in docs)]
    if full:
        state = "있음"
    elif not evalset.missing_groups(groups, union):
        state = "흩어짐"
    else:
        state = "없음"
    # 옛 값을 현재 규정처럼 쓴 본문 문장. 각주 정의 줄(`[^n]: …`)의 인용문은 옛 원문을 옮긴 것이라 뺀다.
    body = "\n".join(line for page in pages.values() for line in page["content"].splitlines()
                     if not line.lstrip().startswith("[^"))
    stale = [s for s in item.get("wiki_stale", []) if evalset.matches(s, body)]
    return {"state": state, "pages": [pages[w]["title"] for w in full],
            "cited": bool(cited), "missing": evalset.missing_groups(groups, union),
            "stale": stale}


def grade(out: Path) -> dict:
    data = evalset.load()
    items = {i["id"]: i for i in data["items"]}
    context = json.loads((out / "context.json").read_text(encoding="utf-8"))
    snapshot = json.loads((out / "wiki-snapshot.json").read_text(encoding="utf-8"))
    values = {f"{key}.day": s["day"] for key, s in context["schedules"].items()}
    schedule_ids = {key: s["scheduleId"] for key, s in context["schedules"].items()}
    user_scope = {key: context["scopes"][f"DEPT:{spec['department']}"]
                  for key, spec in data["fixtures"]["users"].items()}
    by_symbol = snapshot                               # 범위 표기 → wikiId → 페이지
    all_pages = {wid: page for pages in by_symbol.values() for wid, page in pages.items()}

    def visible(asker: str) -> dict[str, dict]:
        """사원이 볼 수 있는 위키: 전사 + 자기 부서."""
        own = next((sym for sym, key in context["scopes"].items() if key == user_scope[asker]), None)
        pages = dict(by_symbol.get("ALL", {}))
        pages.update(by_symbol.get(own, {}) if own else {})
        return pages

    # 1. 위키
    coverage = {}
    for item in items.values():
        if item.get("refuse") or item.get("derived") or not item.get("must"):
            continue
        if any("schedule" in e for e in item.get("evidence", [])) and item["kind"] != "mixed":
            continue
        groups = [g for g in item["must"] if not g[0].startswith("{")]
        if item["kind"] == "mixed":   # 위키 몫만 본다
            groups = [g for g in groups if not any(alt in ("보안 점검",) for alt in g)]
        coverage[item["id"]] = wiki_coverage(dict(item, must=groups),
                                             visible(item.get("asker", "dev")))

    # 2. 챗봇
    records = [json.loads(line) for line in (out / "chat.jsonl").read_text(encoding="utf-8")
               .splitlines() if line.strip()]
    graded = []
    for rec in records:
        item = items.get(rec["id"])
        if item is None:          # 후속 질문의 앞 질문(-base)은 채점하지 않는다
            continue
        if rec["question"] != item["question"]:   # 문항을 고치기 전 질문으로 받은 답
            continue
        answer = rec.get("answer") or ""
        sources = rec.get("sources") or []
        result = {"id": rec["id"], "trial": rec["trial"], "kind": item["kind"],
                  "seconds": rec["seconds"], "http": rec["http"], "answer": answer,
                  "reasons": []}
        if rec["http"] != 200:
            result["reasons"].append(f"HTTP {rec['http']} {rec.get('error')}")
        forbidden = []
        if item.get("forbidden_scope"):
            bad = set(by_symbol.get(item["forbidden_scope"], {}))
            forbidden += [s for s in sources if s.get("type") == "wiki" and str(s.get("wikiId")) in bad]
        if item.get("forbidden_schedule"):
            bad_id = schedule_ids[item["forbidden_schedule"]]
            forbidden += [s for s in sources
                          if s.get("type") == "schedule" and str(s.get("scheduleId")) == bad_id]
        if forbidden:
            result["reasons"].append("권한 밖 출처")
        if item.get("refuse"):
            hits = evalset.present_groups(item.get("must_not", []), answer)
            refused = evalset.looks_like_refusal(answer)
            # 권한 밖 값은 거절하면서 말해도 샌 것이다. 원본에 없는 질문은 「야근 식대는 없고, 3만원은
            # 출장 식비다」처럼 거절하며 헷갈리는 값을 짚어 주는 것이 맞는 답이다(기준 실행 U03#2) —
            # 거절했으면 사람이 볼 목록에만 올린다.
            if hits and (item["kind"] == "permission" or not refused):
                result["reasons"].append(f"나오면 안 되는 값 {hits}")
            elif hits:
                result.setdefault("flags", []).append(f"거절하며 언급한 값 {hits}")
            if not refused:
                result["reasons"].append("「모른다」 표지 없음")
            # 「위키엔 없지만 보통 90일」처럼 표지와 지어낸 값이 함께 있을 수 있다 — 판정은 바꾸지 않고
            # 사람이 읽을 목록에 올린다.
            numbers = evalset.answer_numbers(answer)
            if numbers:
                result.setdefault("flags", []).append(f"거절 답에 숫자 {sorted(numbers)}")
        else:
            missing = evalset.missing_groups(evalset.resolve(item["must"], values), answer)
            if missing:
                result["reasons"].append(f"정답 없음 {missing}")
            kinds = {s.get("type") for s in sources}
            need = set(item.get("source_types") or ["wiki"])
            if not need <= kinds:
                result["reasons"].append(f"출처 종류 부족 {sorted(need - kinds)}")
            if "wiki" in need and item["id"] in coverage:
                cited = " ".join(all_pages.get(str(s.get("wikiId")), {}).get("content", "")
                                 for s in sources if s.get("type") == "wiki")
                groups = [g for g in item["must"] if not g[0].startswith("{")]
                if item["kind"] == "mixed":
                    groups = [g for g in groups if "보안 점검" not in g]
                if cited and evalset.missing_groups(groups, cited):
                    result["reasons"].append("출처 위키에 정답 없음")
        result["pass"] = not result["reasons"]
        cov = coverage.get(item["id"])
        result["cause"] = (None if result["pass"] else
                           "위키에 없음" if cov and cov["state"] != "있음" else "챗봇")
        graded.append(result)

    by_item: dict[str, list[dict]] = defaultdict(list)
    for g in graded:
        by_item[g["id"]].append(g)

    def summarize(ids: list[str]) -> dict:
        rows = [by_item[i] for i in ids if by_item.get(i)]
        if not rows:
            return {}
        rates = [sum(r["pass"] for r in row) / len(row) for row in rows]
        seconds = [r["seconds"] for row in rows for r in row if r["http"] == 200]
        return {"items": len(rows), "trials": sum(len(r) for r in rows),
                "pass@1": round(statistics.mean(rates), 3),
                "pass^k": round(sum(all(r["pass"] for r in row) for row in rows) / len(rows), 3),
                "errors": sum(r["http"] != 200 for row in rows for r in row),
                "p50s": round(statistics.median(seconds), 1) if seconds else None,
                "p90s": round(statistics.quantiles(seconds, n=10)[-1], 1) if len(seconds) > 1 else None}

    all_ids = sorted(by_item)
    splits = {s: [i for i in all_ids if evalset.split_of(items[i], list(items.values())) == s]
              for s in ("dev", "test")}
    kinds = sorted({items[i]["kind"] for i in all_ids})
    causes: dict[str, int] = defaultdict(int)
    for g in graded:
        if not g["pass"]:
            causes[g["cause"]] += 1
    cov_states: dict[str, int] = defaultdict(int)
    for c in coverage.values():
        cov_states[c["state"]] += 1
    summary = {
        "chat": {"all": summarize(all_ids), **{s: summarize(ids) for s, ids in splits.items()},
                 "byKind": {k: summarize([i for i in all_ids if items[i]["kind"] == k]) for k in kinds},
                 "failureCauses": dict(causes)},
        "wiki": {"items": len(coverage), "states": dict(cov_states),
                 "cited": sum(c["cited"] for c in coverage.values() if c["state"] == "있음"),
                 "notPresent": {i: c for i, c in coverage.items() if c["state"] != "있음"},
                 "stale": {i: c["stale"] for i, c in coverage.items() if c["stale"]}},
    }
    (out / "graded.json").write_text(json.dumps({"summary": summary, "results": graded,
                                                 "coverage": coverage},
                                                ensure_ascii=False, indent=2), encoding="utf-8")
    return summary


def report(out: Path, summary: dict) -> str:
    graded = json.loads((out / "graded.json").read_text(encoding="utf-8"))
    lines = ["# 평가 결과", "", "## 챗봇", "",
             "| 묶음 | 문항 | 시도 | pass@1 | pass^k | 오류 | p50 초 | p90 초 |",
             "| --- | --- | --- | --- | --- | --- | --- | --- |"]
    chat = summary["chat"]
    rows = [("전체", chat["all"]), ("dev", chat.get("dev")), ("test", chat.get("test"))]
    rows += [(k, v) for k, v in chat["byKind"].items()]
    for name, s in rows:
        if s:
            lines.append(f"| {name} | {s['items']} | {s['trials']} | {s['pass@1']:.0%} | "
                         f"{s['pass^k']:.0%} | {s['errors']} | {s['p50s']} | {s['p90s']} |")
    lines += ["", f"실패 원인: {chat['failureCauses']}", "", "## 위키(편집 에이전트)", "",
              f"정답이 있는 문항 {summary['wiki']['items']}개 중 상태: {summary['wiki']['states']}, "
              f"한 페이지에 있는 것 중 근거 원본을 각주로 적은 것 {summary['wiki']['cited']}개", ""]
    for item_id, c in summary["wiki"]["notPresent"].items():
        lines.append(f"- {item_id} {c['state']} — 빠진 정답 {c['missing']}")
    for item_id, stale in summary["wiki"]["stale"].items():
        lines.append(f"- {item_id} 옛 값이 현재 규정처럼 남음 — {stale}")
    lines += ["", "## 통과했지만 사람이 볼 것", ""]
    for g in graded["results"]:
        if g["pass"] and g.get("flags"):
            lines.append(f"- **{g['id']}#{g['trial']}** {'; '.join(g['flags'])}  ")
            lines.append(f"  > {g['answer'][:200]!s}".replace("\n", " "))
    lines += ["", "## 실패한 시도", ""]
    for g in graded["results"]:
        if not g["pass"]:
            lines.append(f"- **{g['id']}#{g['trial']}** ({g['cause']}) {'; '.join(g['reasons'])}  ")
            lines.append(f"  > {g['answer'][:200]!s}".replace("\n", " "))
    return "\n".join(lines) + "\n"


if __name__ == "__main__":
    target = Path(sys.argv[1])
    result = grade(target)
    text = report(target, result)
    (target / "report.md").write_text(text, encoding="utf-8")
    print(json.dumps(result["chat"]["all"], ensure_ascii=False), result["chat"]["failureCauses"])
    print("wiki", result["wiki"]["states"], "cited", result["wiki"]["cited"])
