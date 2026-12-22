"""정답 위치 표시 도구(`experiments/eval/gold_annotate.py`) — 합성 자료만 쓴다(판정용 내용 없음)."""
import importlib.util
import json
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


ga = _load("gold_annotate")

PAGES = {"1": {"title": "비밀제목", "content": "## 가\n\n비밀본문 하나\n\n## 나\n\n비밀본문 둘"}}
ITEMS = [{"id": "T01", "split": "test", "answerable": True}, {"id": "T02", "split": "test", "answerable": True},
         {"id": "D01", "split": "dev", "answerable": True}, {"id": "T03", "split": "test", "answerable": False}]


def loc(*pairs):
    return {"locations": [{"wikiId": w, "section_index": i} for w, i in pairs], "note": ""}


def cands(*ids):
    return [{"id": i, "question": "q", "facts": {"0": {"fact": "f", "evidence_quotes": [], "candidates": []}}}
            for i in ids]


def setup(tmp_path, split, a, b, c=None, ids=("T01",)):
    (tmp_path / f"gold-candidates-{split}.json").write_text(json.dumps(cands(*ids)))
    (tmp_path / "gold-annot-A.json").write_text(json.dumps(a))
    (tmp_path / "gold-annot-B.json").write_text(json.dumps(b))
    if c is not None:
        (tmp_path / "gold-annot-C.json").write_text(json.dumps(c))


def test_불일치_개수와_dev_id(tmp_path, capsys):
    a = {"T01": {"0": loc(("1", 0))}, "T02": {"0": loc(("1", 0))}}
    b = {"T01": {"0": loc(("1", 1))}, "T02": {"0": loc(("1", 0))}}
    setup(tmp_path, "dev", a, b, ids=("T01", "T02"))
    assert ga.diff("dev", tmp_path, PAGES) == 0
    out = capsys.readouterr().out
    assert "facts 2, agree 1, disagree 1" in out and "T01#0" in out
    rows = json.loads((tmp_path / "gold-disagreements.json").read_text())
    assert [r["id"] for r in rows] == ["T01"]


def test_C가_불일치를_덮어쓴다(tmp_path):
    gold = tmp_path / "gold.json"
    setup(tmp_path, "dev", {"T01": {"0": loc(("1", 0))}}, {"T01": {"0": loc(("1", 1))}},
          c={"T01": {"0": loc(("1", 1))}})
    assert ga.build("dev", tmp_path, PAGES, [], gold) == 0
    got = json.loads(gold.read_text())
    assert got["T01"]["0"] == [{"wikiId": "1", "section": ga.sections(PAGES["1"]["content"])[1]}]


def test_일치하면_그대로_쓰고_미해결이면_종료코드_1(tmp_path, capsys):
    gold = tmp_path / "gold.json"
    setup(tmp_path, "dev", {"T01": {"0": loc(("1", 0))}}, {"T01": {"0": loc(("1", 1))}})
    assert ga.build("dev", tmp_path, PAGES, [], gold) == 1
    assert "T01#0" in capsys.readouterr().out and not gold.exists()
    setup(tmp_path, "dev", {"T01": {"0": loc(("1", 0))}}, {"T01": {"0": loc(("1", 0))}})
    assert ga.build("dev", tmp_path, PAGES, [], gold) == 0


def test_검증은_빠진_사실과_잘못된_위치를_잡는다(tmp_path, capsys):
    setup(tmp_path, "dev", {"T01": {}}, {"T01": {"0": loc(("9", 0), ("1", 7))}})
    assert ga.diff("dev", tmp_path, PAGES) == 1
    out = capsys.readouterr().out
    assert "missing T01#0" in out and "bad location" in out


def test_병합은_다른_split_항목을_건드리지_않고_일정만_문항은_빈칸(tmp_path, capsys):
    gold = tmp_path / "gold.json"
    gold.write_text(json.dumps({"D01": {"0": [{"wikiId": "1", "section": "옛"}]}}))
    setup(tmp_path, "test", {"T01": {"0": loc(("1", 0))}}, {"T01": {"0": loc(("1", 0))}})
    assert ga.build("test", tmp_path, PAGES, ITEMS, gold) == 0
    got = json.loads(gold.read_text())
    assert got["D01"] == {"0": [{"wikiId": "1", "section": "옛"}]}
    assert got["T02"] == {} and "T03" not in got and "D01" in got and len(got["T01"]["0"]) == 1
    assert "items 2, facts 1, empty 0" in capsys.readouterr().out


def test_test_split_콘솔에는_id와_절_원문이_없다(tmp_path, capsys):
    gold = tmp_path / "gold.json"
    a = {"T01": {"0": loc(("1", 0))}}
    b = {"T01": {"0": loc(("1", 1))}}
    setup(tmp_path, "test", a, b)
    assert ga.diff("test", tmp_path, PAGES) == 0
    assert ga.build("test", tmp_path, PAGES, ITEMS, gold) == 1
    setup(tmp_path, "test", {"T01": {}}, b)
    assert ga.diff("test", tmp_path, PAGES) == 1
    out = capsys.readouterr().out
    assert "disagree 1" in out and "unresolved: 1" in out
    for secret in ("T01", "비밀", "disagree ids"):
        assert secret not in out
    assert (tmp_path / "gold-disagreements.json").exists()


def test_sections_출력(capsys):
    ga.print_sections(PAGES, "1")
    out = capsys.readouterr().out
    assert "=== [1] 비밀제목" in out and "--- section 1: ## 나" in out and "비밀본문 둘" in out


def test_C가_깨졌으면_traceback_없이_종료코드_1(tmp_path, capsys):
    gold = tmp_path / "gold.json"
    a, b = {"T01": {"0": loc(("1", 0))}}, {"T01": {"0": loc(("1", 1))}}
    for split, c in (("dev", {"T01": {"0": {"locations": [{"wikiId": "1"}]}}}),
                     ("test", {"T01": {"0": loc(("9", 0))}})):
        setup(tmp_path, split, a, b, c=c)
        assert ga.build(split, tmp_path, PAGES, ITEMS, gold) == 1
        out = capsys.readouterr().out
        assert "C: " in out if split == "dev" else "검증 오류 1건" in out
        if split == "test":
            for secret in ("T01", "9/0", "비밀"):
                assert secret not in out
    assert not gold.exists()


def test_C는_불일치만_적어도_통과한다(tmp_path):
    gold = tmp_path / "gold.json"
    setup(tmp_path, "dev", {"T01": {"0": loc(("1", 0))}}, {"T01": {"0": loc(("1", 0))}}, c={})
    assert ga.build("dev", tmp_path, PAGES, [], gold) == 0


def test_더는_답할_수_있는_문항이_아닌_gold_항목은_경고한다(tmp_path, capsys):
    gold = tmp_path / "gold.json"
    gold.write_text(json.dumps({"T03": {}, "GONE": {}, "D01": {}}))
    setup(tmp_path, "test", {"T01": {"0": loc(("1", 0))}}, {"T01": {"0": loc(("1", 0))}})
    assert ga.build("test", tmp_path, PAGES, ITEMS, gold) == 0
    out = capsys.readouterr().out
    assert "warn" in out and "1건" in out
    for secret in ("T03", "GONE", "T01"):
        assert secret not in out
    setup(tmp_path, "dev", {"T01": {"0": loc(("1", 0))}}, {"T01": {"0": loc(("1", 0))}})
    items = ITEMS + [{"id": "D02", "split": "dev", "answerable": False}]
    gold.write_text(json.dumps({"D02": {}}))
    assert ga.build("dev", tmp_path, PAGES, items, gold) == 0
    assert "D02" in capsys.readouterr().out
