"""정답 위치 표시 도구 — 두 주석자(A·B)가 사실마다 {wikiId, section_index} 를 적고, 판정자(C)가 갈린 것을 정해,
`wiki/v1/gold.json` 의 절 원문으로 바꾼다.

판정용(test) 문항의 내용이 통제 세션에 새지 않도록, split 이 test 면 콘솔에는 개수만 찍는다(id·절 원문 없음).

    uv run --extra deepagents python experiments/eval/gold_annotate.py sections [wikiId]
    uv run --extra deepagents python experiments/eval/gold_annotate.py diff  --split dev --dir DIR
    uv run --extra deepagents python experiments/eval/gold_annotate.py build --split dev --dir DIR

DIR 의 파일: gold-candidates-<split>.json (`gold.py candidates --out`), gold-annot-A.json, gold-annot-B.json,
(선택) gold-annot-C.json. 주석 형식: `{문항id: {사실번호: {"locations": [{"wikiId", "section_index"}], "note": ""}}}`.
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import evalset  # noqa: E402
from gold import all_pages, sections, snapshot  # noqa: E402

GOLD_PATH = HERE / "wiki" / "v1" / "gold.json"


def _wid_key(wid: str):
    return (0, int(wid), "") if wid.isdigit() else (1, 0, wid)


def print_sections(pages: dict[str, dict], want: str | None = None) -> None:
    for wid in sorted(pages, key=_wid_key):
        if want and str(wid) != want:
            continue
        page = pages[wid]
        print(f"=== [{wid}] {page.get('title')}")
        for i, s in enumerate(sections(page["content"])):
            print(f"--- section {i}: {s.splitlines()[0] if s.strip() else ''}")
            if want:
                print(s)


def locset(entry: dict) -> frozenset:
    return frozenset((str(loc["wikiId"]), int(loc["section_index"])) for loc in entry["locations"])


def _read(dir_: Path, name: str):
    return json.loads((dir_ / name).read_text(encoding="utf-8"))


def validate(cands: list[dict], ann: dict, name: str, pages: dict[str, dict], partial: bool = False) -> list[str]:
    """`partial` 이면 적힌 칸만 본다(C 는 불일치만 적으므로 빠진 칸은 오류가 아니다)."""
    errs = []
    for row in cands:
        for fn in row["facts"]:
            entry = ann.get(row["id"], {}).get(fn)
            if entry is None:
                if not partial:
                    errs.append(f"{name}: missing {row['id']}#{fn}")
                continue
            try:
                locs = locset(entry)
            except (KeyError, TypeError, ValueError):
                errs.append(f"{name}: malformed {row['id']}#{fn}")
                continue
            for wid, idx in locs:
                if wid not in pages or not 0 <= idx < len(sections(pages[wid]["content"])):
                    errs.append(f"{name}: bad location {row['id']}#{fn} {wid}/{idx}")
    return errs


def diff(split: str, dir_: Path, pages: dict[str, dict]) -> int:
    show = split != "test"
    cands = _read(dir_, f"gold-candidates-{split}.json")
    a, b = _read(dir_, "gold-annot-A.json"), _read(dir_, "gold-annot-B.json")
    errs = validate(cands, a, "A", pages) + validate(cands, b, "B", pages)
    if errs:
        print("\n".join(errs) if show else f"검증 오류 {len(errs)}건(내용은 찍지 않는다)")
        return 1
    out, total, same = [], 0, 0
    for row in cands:
        for fn, f in row["facts"].items():
            total += 1
            la, lb = locset(a[row["id"]][fn]), locset(b[row["id"]][fn])
            if la == lb:
                same += 1
                continue
            out.append({
                "id": row["id"], "fact_no": fn, "question": row["question"], "fact": f["fact"],
                "evidence_quotes": f["evidence_quotes"],
                "A": {"locations": sorted(la), "note": a[row["id"]][fn].get("note", "")},
                "B": {"locations": sorted(lb), "note": b[row["id"]][fn].get("note", "")},
                "sections": {f"{w}/{i}": {"title": pages[w]["title"], "text": sections(pages[w]["content"])[i]}
                             for w, i in sorted(la | lb)}})
    (dir_ / "gold-disagreements.json").write_text(json.dumps(out, ensure_ascii=False, indent=1), encoding="utf-8")
    print(f"facts {total}, agree {same}, disagree {len(out)}")
    if show:
        print("disagree ids:", " ".join(f"{d['id']}#{d['fact_no']}" for d in out))
    return 0


def build(split: str, dir_: Path, pages: dict[str, dict], items: list[dict], gold_path: Path = GOLD_PATH) -> int:
    show = split != "test"
    cands = _read(dir_, f"gold-candidates-{split}.json")
    a, b = _read(dir_, "gold-annot-A.json"), _read(dir_, "gold-annot-B.json")
    errs = validate(cands, a, "A", pages) + validate(cands, b, "B", pages)
    if errs:
        print("\n".join(errs) if show else f"검증 오류 {len(errs)}건(내용은 찍지 않는다)")
        return 1
    c_path = dir_ / "gold-annot-C.json"
    c = json.loads(c_path.read_text(encoding="utf-8")) if c_path.exists() else {}
    errs = validate(cands, c, "C", pages, partial=True)
    if errs:
        print("\n".join(errs) if show else f"검증 오류 {len(errs)}건(내용은 찍지 않는다)")
        return 1
    new, missing = {}, []
    for row in cands:
        g = new.setdefault(row["id"], {})
        for fn in row["facts"]:
            la, lb = locset(a[row["id"]][fn]), locset(b[row["id"]][fn])
            if fn in c.get(row["id"], {}):
                locs = locset(c[row["id"]][fn])
            elif la == lb:
                locs = la
            else:
                missing.append(f"{row['id']}#{fn}")
                continue
            bad = [(w, i) for w, i in locs if w not in pages or not 0 <= i < len(sections(pages[w]["content"]))]
            if bad:
                missing.append(f"{row['id']}#{fn}(bad C)")
                continue
            g[fn] = [{"wikiId": w, "section": sections(pages[w]["content"])[i]} for w, i in sorted(locs)]
    if missing:
        print(f"unresolved: {' '.join(missing)}" if show else f"unresolved: {len(missing)}건(내용은 찍지 않는다)")
        return 1
    for item in items:
        if item.get("split") == split and item.get("answerable") and item["id"] not in new:
            new[item["id"]] = {}
    gold = json.loads(gold_path.read_text(encoding="utf-8")) if gold_path.exists() else {}
    gold.update(new)
    gold_path.write_text(json.dumps(gold, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    empty = sum(1 for v in new.values() for locs in v.values() if not locs)
    print(f"wrote gold ({split}): items {len(new)}, facts {sum(len(v) for v in new.values())}, empty {empty}")
    _warn_stale(split, gold, items, show)
    return 0


def _warn_stale(split: str, gold: dict, items: list[dict], show: bool) -> None:
    """이 split 의 정답 위치 중 데이터셋에서 답할 수 있는 문항이 아니게 된 것을 알린다(지우지는 않는다).
    데이터셋에 아예 없는 id 는 어느 split 인지 모르므로 수만 센다. 판정용은 id 도 찍지 않는다."""
    by_id = {i["id"]: i for i in items}
    stale = sorted(k for k in gold if k in by_id and by_id[k].get("split") == split
                   and not by_id[k].get("answerable"))
    orphans = sum(k not in by_id for k in gold)
    if stale:
        print(f"warn: 데이터셋에서 답할 수 있는 문항이 아닌데 gold 에 남은 {split} 항목 {len(stale)}건"
              + (f": {' '.join(stale)}" if show else "(내용은 찍지 않는다)"))
    if orphans:
        print(f"warn: 데이터셋에 없는 id 가 gold 에 {orphans}건 남아 있다(내용은 찍지 않는다)")


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    sec = sub.add_parser("sections")
    sec.add_argument("wiki_id", nargs="?")
    for name in ("diff", "build"):
        p = sub.add_parser(name)
        p.add_argument("--split", choices=("dev", "test"), required=True)
        p.add_argument("--dir", required=True)
    args = ap.parse_args(argv)
    pages = all_pages(snapshot())
    if args.cmd == "sections":
        print_sections(pages, args.wiki_id)
        return 0
    if args.cmd == "diff":
        return diff(args.split, Path(args.dir), pages)
    return build(args.split, Path(args.dir), pages, evalset.load()["items"])


if __name__ == "__main__":
    raise SystemExit(main())
