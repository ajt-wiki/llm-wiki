"""평가 위키 판 1 의 사실별 정답 위치(`experiments/eval/gold.py`)."""
import importlib.util
import json
import sys
from pathlib import Path

EVAL = Path(__file__).resolve().parents[2] / "experiments" / "eval"
SNAPSHOT = EVAL / "wiki" / "v1" / "wiki-snapshot.json"


def _load(name: str):
    spec = importlib.util.spec_from_file_location(f"eval_{name}", EVAL / f"{name}.py")
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    sys.path.insert(0, str(EVAL))
    spec.loader.exec_module(module)
    return module


evalset = _load("evalset")
gold = _load("gold")


def test_적힌_절은_모두_스냅숏_본문에_있다():
    # 판정용 문항의 id·절 원문이 실패 메시지에 실리지 않게, 개발용만 목록으로 비교하고 나머지는 개수로 본다.
    g = gold.load()
    split_of = {i["id"]: i.get("split") for i in evalset.load()["items"]}
    found = gold.check(g, json.loads(SNAPSHOT.read_text()))
    dev = [p for p in found if split_of.get(p.split("/", 1)[0]) == "dev"]
    assert dev == []
    n = len(found)  # 실패 출력에 id·절 원문이 찍히지 않게 개수를 먼저 센다
    assert n == 0, f"스냅숏에 없는 절 {n}건"


def test_후보는_근거_숫자가_든_절을_먼저_준다():
    pages = {"1": {"content": "## 숙박\n\n광역시 1박 100,000원\n\n## 교통\n\n실비 정산"}}
    fact = {"text": "광역시 숙박 한도는 1박 10만 원이다", "evidence": [0]}
    assert gold.candidates(fact, [{"quote": "| 광역시 | 100,000원 |"}], pages)[0][0] == "1"


def test_개발용_문항은_모두_정답_위치가_적혀_있다():
    g = gold.load()
    assert all(i["id"] in g for i in evalset.load()["items"] if i["answerable"] and i["split"] == "dev")


def test_후보는_최대_5개이고_숫자_겹침이_앞선다():
    pages = {str(n): {"content": f"## 절{n}\n\n한도 {n}00원 안내 문장"} for n in range(1, 9)}
    pages["9"] = {"content": "## 정답\n\n한도 777원 안내 문장"}
    got = gold.candidates({"text": "x", "evidence": [0]}, [{"quote": "한도 777원 안내 문장"}], pages)
    assert len(got) == 5 and got[0][0] == "9"


def test_check_는_본문에_없는_절과_없는_페이지를_잡는다():
    snap = {"ALL": {"1": {"title": "t", "content": "## 가\n\n본문"}}}
    bad = {"X": {"0": [{"wikiId": "1", "section": "없는 글"}, {"wikiId": "2", "section": "본문"}]}}
    assert len(gold.check(bad, snap)) == 2
    assert gold.check({"X": {"0": [{"wikiId": "1", "section": "## 가\n\n본문"}]}}, snap) == []


def test_answerable_in_wiki_는_모든_사실에_위치가_있어야_참():
    item = {"id": "X", "answerable": True, "facts": [{}, {}]}
    loc = [{"wikiId": "1", "section": "s"}]
    assert gold.answerable_in_wiki(item, {"X": {"0": loc, "1": loc}})
    assert not gold.answerable_in_wiki(item, {"X": {"0": loc, "1": []}})
    assert not gold.answerable_in_wiki({"id": "Y", "answerable": False, "facts": []}, {"Y": {}})


def test_grade_sections_는_gold_sections_와_같다():
    grade = _load("grade")
    page = "# A\n\n가\n\n## B\n\n나\n[^1]: 인용"
    assert grade.sections(page) == gold.sections(page)
    assert grade.sections.__module__ == "gold"


def test_check_는_절_단위와_똑같을_때만_받는다():
    """본문의 짧은 조각(「본문」)은 절이 아니다 — 주석 실수로 아무 글자나 적혀도 통과하던 구멍(Task 4 검토)."""
    snap = {"ALL": {"1": {"title": "t", "content": "## 가\n\n본문 첫 문장. 둘째 문장.\n"}}}
    assert len(gold.check({"X": {"0": [{"wikiId": "1", "section": "본문"}]}}, snap)) == 1
    assert len(gold.check({"X": {"0": [{"wikiId": "1", "section": "## 가\n\n본문 첫 문장."}]}}, snap)) == 1
    unit = gold.sections(snap["ALL"]["1"]["content"])[0]
    assert gold.check({"X": {"0": [{"wikiId": "1", "section": unit}]}}, snap) == []


def test_답할_수_있는데_정답_위치가_빠진_문항을_잡는다():
    """빠진 칸은 「위키에 없음」(`[]`)과 다르다 — 안 적은 것이다(Task 6 검토)."""
    items = [{"id": "A", "split": "dev", "answerable": True, "facts": [{}, {}]},
             {"id": "B", "split": "test", "answerable": True, "facts": [{}]},
             {"id": "C", "split": "dev", "answerable": False, "facts": []},
             {"id": "D", "split": "dev", "answerable": True, "facts": [{}]},
             {"id": "S", "split": "dev", "answerable": True, "facts": []}]
    g = {"A": {"0": [{"wikiId": "1", "section": "s"}]}, "D": {"0": []}, "S": {}}
    assert [(split, p.split(":")[0]) for split, p in gold.coverage_problems(items, g)] == [
        ("dev", "A"), ("test", "B")]
    assert gold.has_entry(items[3], g) and not gold.answerable_in_wiki(items[3], g)


def test_지금_데이터는_정답_위치가_빠진_문항이_없다():
    # 판정용은 개수만 본다 — 실패해도 판정용 id 가 화면에 찍히지 않게.
    problems = gold.coverage_problems(evalset.load()["items"], gold.load())
    assert [p for split, p in problems if split == "dev"] == []
    n = len([p for split, p in problems if split == "test"])  # 실패 출력에 id가 찍히지 않게 개수를 먼저 센다
    assert n == 0, f"정답 위치가 빠진 판정용 문항 {n}건"


def test_판정용_후보는_out_없이_화면에_내지_않는다(capsys):
    assert gold.main(["candidates", "--split", "test"]) != 0
    captured = capsys.readouterr()
    assert captured.out == ""
    assert "--out" in captured.err
