"""통계·보고서·짝 비교(`stats.py`·`compare.py`·`grade.build_report`). 손으로 계산한 값. 판정기는 부르지 않는다.
판정용(test) 문항은 손으로 만든 가짜(`ZZ-TEST-99`)만 쓴다 — 진짜 판정용 문항은 읽지 않는다."""
import importlib.util
import json
import math
import statistics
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


stats = _load("stats")
grade = _load("grade")
compare = _load("compare")


def test_평균과_구간():
    m, lo, hi = stats.mean_ci([1, 0, -1, 1])
    assert m == 0.25 and round(hi - m, 4) == round(1.96 * statistics.stdev([1, 0, -1, 1]) / 2, 4)
    assert round(m - lo, 4) == round(hi - m, 4)


def test_시도가_하나뿐이면_구간이_없다():
    m, lo, hi = stats.mean_ci([1])
    assert m == 1 and math.isnan(lo) and math.isnan(hi)


def test_문항별_시도_평균은_빠진_기록을_뺀다():
    rows = [{"id": "a", "score": 1}, {"id": "a", "score": 0}, {"id": "b", "score": None}, {"id": "c", "score": -1}]
    assert stats.item_means(rows) == {"a": 0.5, "c": -1.0}


def test_짝_차이는_두_쪽에_다_있는_문항만():
    assert stats.paired_diff({"a": 1, "b": 0}, {"a": 1, "b": 1, "c": -1})[3] == 2


def test_짝_차이_구간():
    # 차이 1,1,1,0 → 평균 .75, 표본표준편차 .5, 반너비 1.96*.5/2 = .49
    m, lo, hi, n = stats.paired_diff({k: 0 for k in "abcd"}, {"a": 1, "b": 1, "c": 1, "d": 0})
    assert (m, n) == (0.75, 4) and round(lo, 4) == 0.26 and round(hi, 4) == 1.24


def test_잡음_분해():
    rows = [{"id": "a", "score": 1}, {"id": "a", "score": 0}, {"id": "b", "score": 1}, {"id": "b", "score": 1}]
    n = stats.noise(rows)
    assert n["within"] == 0.25 and n["k"] == 2 and n["n"] == 2
    assert n["between"] == 0          # var([.5, 1]) = .125, within/k = .125 → 0


def test_문항_사이_분산이_있으면_between_이_양수다():
    rows = [{"id": i, "score": s} for i, v in {"a": [1, 1], "b": [-1, -1], "c": [0, 0]}.items() for s in v]
    n = stats.noise(rows)
    assert n["within"] == 0 and n["between"] == 1.0   # 평균 1,-1,0 의 표본분산 = 1


def test_mde_공식():
    assert stats.mde(0.1, 0.25, 2, 100) == pytest.approx(1.96 * math.sqrt((0.1 + 2 * 0.25 / 2) / 100))


def test_채택_규칙():
    assert stats.decide((0.1, 0.02, 0.18), (0.0, -0.03, 0.03)) == "채택"
    assert stats.decide((0.1, 0.02, 0.18), (0.05, 0.01, 0.09)) == "기각"
    assert stats.decide((0.1, -0.01, 0.21), (0.0, -0.03, 0.03)) == "가를 수 없음"
    assert stats.decide((0.1, float("nan"), float("nan")), (0.0, float("nan"), float("nan"))) == "가를 수 없음"


# --- 가짜 graded.json ---------------------------------------------------------------------------

SUMMARY = {"mode": "full", "judge_id": "m:abc", "dataset_sha": "d" * 64, "wiki_hash": "w" * 64,
           "asOf": "2026-12-18", "records": 0, "scored": 0, "judged": 0, "errors": 0, "stale_date": 0,
           "trace_missing": 0, "trace_missing_permission": 0, "gold_missing": 0, "judge_incomplete": 0,
           "malformed_verdict": 0, "not_judged": 0, "base": 0, "unknown_id": 0, "question_changed": 0,
           "duplicate": 0, "rerun": [], "splits": {}}
STAGE0 = {"pick": True, "read": True, "shown": True, "cite": True, "permission": True}


def _row(item_id, trial, split, label, *, cause=None, verdict=None, alerts=(), answerable=True, in_wiki=True,
         abstained=False, stale=False):
    score = {"correct": 1, "unknown": 0, "wrong": -1}.get(label)
    if stale:                       # 날짜 넘긴 기록은 채점에서 빠진다(판정도 점수도 없음)
        label = score = None
    return {"id": item_id, "trial": trial, "split": split, "kind": "fact", "label": label, "score": score,
            "stages": dict(STAGE0), "cause": cause, "verdict": verdict, "judge_id": "m:abc",
            "stale_date": stale, "trace_missing": False, "gold_missing": False,
            "answerable_in_wiki": in_wiki, "partial": False, "judge_incomplete": False,
            "malformed_verdict": False, "not_judged": False, "answerable": answerable,
            "abstained": abstained, "alerts": list(alerts)}


def _split_summary(rows):
    return grade._split_summary(rows)


def _graded(rows, **overrides):
    summary = {**SUMMARY, **overrides, "records": len(rows), "scored": sum(r["score"] is not None for r in rows),
               "splits": {s: _split_summary([r for r in rows if r["split"] == s])
                          for s in ("dev", "test") if any(r["split"] == s for r in rows)}}
    return {"summary": summary, "results": rows}


def _write(folder: Path, graded: dict) -> Path:
    folder.mkdir(parents=True, exist_ok=True)
    (folder / "graded.json").write_text(json.dumps(graded, ensure_ascii=False), encoding="utf-8")
    return folder


# --- 짝 비교 -----------------------------------------------------------------------------------

def _test_rows(scores):
    return [_row(f"T{n}", t, "test", {1: "correct", 0: "unknown", -1: "wrong"}[s])
            for n, trials in enumerate(scores) for t, s in enumerate(trials, 1)]


@pytest.mark.parametrize("key,value", [("judge_id", "other:xyz"), ("dataset_sha", "e" * 64),
                                       ("wiki_hash", "x" * 64), ("asOf", "2026-12-19")])
def test_판정기_문항판_위키_날짜가_다르면_비교를_거부한다(tmp_path, key, value, capsys):
    rows = _test_rows([[0, 0], [0, 0]])
    base = _write(tmp_path / "base", _graded(rows))
    new = _write(tmp_path / "new", _graded(rows, **{key: value}))
    with pytest.raises(compare.CompareRefused, match=key):
        compare.compare(base, new)
    assert compare.main([str(base), str(new)]) == 2
    assert not list(new.glob("compare*.md"))


def test_기록_없는_해시도_거부한다(tmp_path):
    rows = _test_rows([[0, 0], [0, 0]])
    base = _write(tmp_path / "base", _graded(rows, wiki_hash=None))
    new = _write(tmp_path / "new", _graded(rows, wiki_hash=None))
    with pytest.raises(compare.CompareRefused):
        compare.compare(base, new)


def _validated(monkeypatch, tmp_path, **fields):
    path = tmp_path / "judge-validation.json"
    path.write_text(json.dumps({"model": "m", "judge_id": "m:abc", "n": 100, "agreement": 0.96,
                                "wrong_recall": 0.92, "correct_as_wrong": 0.03, "status": "통과",
                                "secret_extra": "X", **fields}), encoding="utf-8")
    for mod in (grade.stats, compare.stats):
        monkeypatch.setattr(mod, "VALIDATION_PATH", path)


def test_짝_비교는_채택을_내고_compare_test_md_를_쓴다(tmp_path, monkeypatch):
    _validated(monkeypatch, tmp_path)
    base = _write(tmp_path / "base", _graded(_test_rows([[0, 0]] * 4)))
    new = _write(tmp_path / "new", _graded(_test_rows([[1, 1]] * 4)))
    assert compare.main([str(base), str(new)]) == 0
    text = (new / "compare-test.md").read_text(encoding="utf-8")
    assert "판정: 채택" in text and "점수 차이(새 − 기준): +1.000" in text
    assert "T0" not in text                                  # 문항 id 가 없다
    assert "tau2" in text and "mde" in text


def _dev_rows(scores):
    return [_row(f"D{n}", t, "dev", {1: "correct", 0: "unknown", -1: "wrong"}[s])
            for n, trials in enumerate(scores) for t, s in enumerate(trials, 1)]


def test_개발용_비교는_숫자만_내고_채택_판정을_내지_않는다(tmp_path, monkeypatch):
    """스펙 반목표 2: 채택·기각은 판정용(test)에서만 정한다."""
    _validated(monkeypatch, tmp_path)
    base = _write(tmp_path / "base", _graded(_dev_rows([[0, 0]] * 4)))
    new = _write(tmp_path / "new", _graded(_dev_rows([[1, 1]] * 4)))
    text = compare.compare(base, new, "dev")
    assert "점수 차이(새 − 기준): +1.000" in text
    assert "판정:" not in text and "결정 보류" not in text      # 채택·기각·가를 수 없음 어느 것도 내지 않는다
    assert "진단용" in text


def test_개발용_비교는_판정용_비교_파일을_덮어쓰지_않는다(tmp_path, monkeypatch):
    _validated(monkeypatch, tmp_path)
    base = _write(tmp_path / "base", _graded(_test_rows([[0, 0]] * 4) + _dev_rows([[0, 0]] * 4)))
    new = _write(tmp_path / "new", _graded(_test_rows([[1, 1]] * 4) + _dev_rows([[0, 0]] * 4)))
    assert compare.main([str(base), str(new), "--split", "test"]) == 0
    test_text = (new / "compare-test.md").read_text(encoding="utf-8")
    assert compare.main([str(base), str(new), "--split", "dev"]) == 0
    assert (new / "compare-test.md").read_text(encoding="utf-8") == test_text
    assert "진단용" in (new / "compare-dev.md").read_text(encoding="utf-8")
    assert not (new / "compare.md").exists()


def test_검증_파일에_status_가_없으면_결정을_보류한다(tmp_path, monkeypatch):
    path = tmp_path / "judge-validation.json"
    path.write_text(json.dumps({"model": "m", "judge_id": "m:abc", "n": 100, "agreement": 0.96,
                                "wrong_recall": 0.92, "correct_as_wrong": 0.03}), encoding="utf-8")
    for mod in (grade.stats, compare.stats):
        monkeypatch.setattr(mod, "VALIDATION_PATH", path)
    base = _write(tmp_path / "base", _graded(_test_rows([[0, 0]] * 4)))
    new = _write(tmp_path / "new", _graded(_test_rows([[1, 1]] * 4)))
    text = compare.compare(base, new)
    assert "결정 보류" in text and "판정: 채택" not in text


def test_틀림이_뚜렷이_늘면_기각한다(tmp_path, monkeypatch):
    _validated(monkeypatch, tmp_path)
    base = _write(tmp_path / "base", _graded(_test_rows([[0, 0]] * 4)))
    new = _write(tmp_path / "new", _graded(_test_rows([[-1, -1]] * 4)))
    assert "판정: 기각" in compare.compare(base, new)


def test_판정_미완이_있으면_채택_판정을_내지_않는다(tmp_path, monkeypatch):
    _validated(monkeypatch, tmp_path)
    base = _write(tmp_path / "base", _graded(_test_rows([[0, 0]] * 4)))
    new = _write(tmp_path / "new", _graded(_test_rows([[1, 1]] * 4), judge_incomplete=2))
    text = compare.compare(base, new)
    assert "판정 미완" in text and "판정: 채택" not in text and "채택 판정 없음" in text


# --- 보고서 ------------------------------------------------------------------------------------

SECRET = "SECRET-REASON-텍스트"


def _report_rows():
    verdict = {"facts": [{"index": 0, "verdict": "contradicted", "reason": SECRET}],
               "unsupported": [{"claim": "SECRET-CLAIM", "reason": SECRET}], "abstained": False, "unsure": False}
    return [
        _row("F01", 1, "dev", "correct"),
        _row("F02", 1, "dev", "wrong", cause="답", verdict={**verdict, "facts": [
            {"index": 0, "verdict": "contradicted", "reason": "DEV-REASON"}], "unsupported": []},
            alerts=["사실 0: 숫자 ['9'] 가 답에 있는데 판정 contradicted"]),
        _row("U01", 1, "dev", "correct", answerable=True, in_wiki=False, abstained=True, cause="위키"),
        _row("ZZ-TEST-99", 1, "test", "wrong", cause="답", verdict=verdict, alerts=["판정기가 확신 없음(unsure)"]),
        _row("ZZ-TEST-99", 2, "test", "correct"),
        _row("ZZ-TEST-98", 1, "test", "unknown", stale=True),
    ]


def test_판정용_문항의_개별_내용은_보고서에_없다(tmp_path):
    graded = _graded(_report_rows())
    _write(tmp_path, graded)
    text = grade.build_report(graded, tmp_path)
    assert "ZZ-TEST" not in text and SECRET not in text and "SECRET-CLAIM" not in text
    assert "F02#1" in text and "DEV-REASON" in text           # 개발용은 싣는다
    assert "test: 숫자 경보·확신 없음 1건" in text and "날짜 넘김) 1건" in text   # 판정용은 개수만


def test_화면_출력에도_판정용_문항_내용이_없다(tmp_path):
    graded = _graded(_report_rows())
    _write(tmp_path, graded)
    shown = grade.console(tmp_path, graded["summary"])
    assert "ZZ-TEST" not in shown and SECRET not in shown


def test_위키_원인은_실패_원인과_따로_센다(tmp_path):
    text = grade.build_report(_graded(_report_rows()), tmp_path)
    cause_line = next(l for l in text.splitlines() if l.startswith("- dev: 답"))
    assert "위키" not in cause_line                          # 원인 표에 「위키」가 없다
    assert "- dev 「위키」: 0.333" in text and "실패 원인이 아니다" in text and "### 위키 (실패 아님)" in text


def test_위키에_없는_사실에_값을_지어낸_답은_위키가_아니라_답_원인이다():
    item = {"id": "X", "answerable": True}
    assert grade.first_failure(item, ALL_STAGES, "wrong", False) == "답"
    assert grade.first_failure(item, ALL_STAGES, "correct", False) == "위키"
    assert grade.first_failure(item, ALL_STAGES, None, False) == "위키"


ALL_STAGES = {"pick": None, "read": None, "shown": None, "cite": None, "permission": True}


def test_깔때기와_원인은_문항_단위로_묶는다(tmp_path):
    # D1: 시도 2개 중 1개가 ② 읽기 실패(원인 읽기) → 문항 통과율 .5 · D2: 둘 다 통과 → 평균 (0.5+1)/2 = .75
    rows = [_row("D1", 1, "dev", "unknown", cause="읽기"), _row("D1", 2, "dev", "correct"),
            _row("D2", 1, "dev", "correct"), _row("D2", 2, "dev", "correct")]
    rows[0]["stages"]["read"] = False
    text = grade.build_report(_graded(rows), tmp_path)
    assert "② 읽기 0.750 [0.260, 1.240] (문항 2)" in text         # 평균 .75, 표준편차 .3536, 반너비 1.96*.3536/√2 = .49
    assert "읽기 0.250 [-0.240, 0.740] (문항 1)" in text          # 문항별 .5, 0 → 평균 .25 ± .49
    assert "④ 답 0.750" in text


def test_판정용_깔때기와_원인에도_문항_id가_없다(tmp_path):
    text = grade.build_report(_graded(_report_rows()), tmp_path)
    assert "ZZ-TEST" not in text and "- test: 답" in text


def test_머리에_점수에서_뺀_기록_수와_판정_미완_경고가_있다(tmp_path):
    graded = _graded(_report_rows(), judge_incomplete=3, malformed_verdict=1, gold_missing=2, trace_missing=4,
                     trace_missing_permission=1, stale_date=5, errors=6)
    text = grade.build_report(graded, tmp_path)
    head = text.split("## 본 지표")[0]
    assert "판정 미완 3건" in head and head.index("판정 미완 3건") < head.index("점수에서 뺀")
    for label, n in (("판정 형식 어긋남", 1), ("정답 위치 없음", 2), ("단계 기록 없음", 4),
                     ("단계 기록 없음 중 권한 밖 출처", 1), ("날짜 넘김", 5)):
        assert f"{label} {n}" in head
    assert "0점으로 센 기록(점수에 들어간다): 오류 6" in head and "오류 6" not in head.split("0점으로")[0]
    assert "기준 라벨은 Claude 가 만들었고 사람 검증은 아니다" in text


def test_본_지표는_문항_단위로_묶는다(tmp_path):
    # test: T99 = 시도 [-1, +1] → 평균 0, 정확 .5, 틀림 .5 · 위 98 은 stale 이라 점수 없음
    text = grade.build_report(_graded(_report_rows()), tmp_path)
    assert "| 평균 점수 | 0.000 [구간 없음] |" in text and "| 틀림률 | 0.500 [구간 없음] |" in text


def test_거절_재현율은_답할_수_없음과_위키에_없음을_함께_센다(tmp_path):
    rows = [_row("U1", 1, "dev", "correct", answerable=False, abstained=True),
            _row("U2", 1, "dev", "correct", in_wiki=False, abstained=True),
            _row("U3", 1, "dev", "wrong", answerable=False, abstained=False),
            _row("A1", 1, "dev", "unknown", abstained=True)]
    text = grade.build_report(_graded(rows), tmp_path)
    assert "| 거절 재현율 | 0.667" in text and "| 잘못 거절한 비율 | 1.000" in text


def test_단계만_채점한_결과도_보고서가_나온다(tmp_path):
    rows = [{**_row("F01", 1, "dev", None, cause="읽기"), "not_judged": True}]
    graded = _graded(rows, mode="stages-only", judge_id=None)
    text = grade.build_report(graded, tmp_path)
    assert "점수 지표 없음" in text and "단계만 채점" in text and "읽기" in text


def test_판정기_검증_수치는_정해진_칸만_싣고_판정기가_같을_때만이다(tmp_path, monkeypatch):
    _validated(monkeypatch, tmp_path)
    text = grade.build_report(_graded(_report_rows()), tmp_path)
    assert "agreement 0.96" in text and "wrong_recall 0.92" in text and "secret_extra" not in text
    _validated(monkeypatch, tmp_path, judge_id="other:1")
    text = grade.build_report(_graded(_report_rows()), tmp_path)
    assert "agreement" not in text and "판정기 검증 전" in text


def test_검증_파일이_없으면_결정을_보류한다(tmp_path, monkeypatch):
    for mod in (grade.stats, compare.stats):
        monkeypatch.setattr(mod, "VALIDATION_PATH", tmp_path / "none.json")
    base = _write(tmp_path / "base", _graded(_test_rows([[0, 0]] * 4)))
    new = _write(tmp_path / "new", _graded(_test_rows([[1, 1]] * 4)))
    text = compare.compare(base, new)
    assert "판정기 검증 전 — 결정 보류" in text and "+1.000" in text     # 숫자는 그대로 나온다


def test_판정기가_다르거나_검증_미달이면_결정을_보류한다(tmp_path, monkeypatch):
    base = _write(tmp_path / "base", _graded(_test_rows([[0, 0]] * 4)))
    new = _write(tmp_path / "new", _graded(_test_rows([[1, 1]] * 4)))
    _validated(monkeypatch, tmp_path, judge_id="other:1")
    assert "판정기 검증 전 — 결정 보류" in compare.compare(base, new)
    _validated(monkeypatch, tmp_path, status="검증 미달")
    text = compare.compare(base, new)
    assert "판정기 검증 미달 — 결정 보류" in text and "판정: 채택" not in text


def test_단계만_채점한_결과는_해시_대조_전에_이유를_말하고_거른다(tmp_path):
    rows = [_row("D1", 1, "dev", None)]
    g = _graded(rows, mode="stages-only", judge_id=None, wiki_hash=None)
    base, new = _write(tmp_path / "b", g), _write(tmp_path / "n", g)
    text = compare.compare(base, new, "dev")
    assert "단계만 채점" in text and "판정:" not in text


def test_시도_횟수가_다르면_경고한다(tmp_path, monkeypatch):
    _validated(monkeypatch, tmp_path)
    base = _write(tmp_path / "base", _graded(_test_rows([[0, 0]] * 4)))
    new = _write(tmp_path / "new", _graded(_test_rows([[1, 1, 1]] * 4)))
    assert "경고: 두 쪽의 시도 횟수가 다르다(기준 2회, 새 3회)" in compare.compare(base, new)


def test_단계만_채점한_깔때기의_답_칸은_판정_안_함이다(tmp_path):
    rows = [{**_row("F01", 1, "dev", None, cause="읽기"), "not_judged": True}]
    text = grade.build_report(_graded(rows, mode="stages-only", judge_id=None), tmp_path)
    assert "④ 답 판정 안 함" in text


# --- 숫자 경보 ---------------------------------------------------------------------------------

def test_숫자_경보():
    item = {"id": "N1", "facts": [{"text": "출장 식비는 3만원이다.", "evidence": [0]}]}
    v = lambda verdict, unsure=False: {"facts": [{"index": 0, "verdict": verdict, "reason": "r"}],
                                       "unsupported": [], "abstained": False, "unsure": unsure}
    assert grade.number_alerts(item, v("missing"), "식비는 3만원입니다") != []
    assert grade.number_alerts(item, v("stated"), "식비를 드려요") != []
    assert grade.number_alerts(item, v("stated"), "식비는 3만원") == []
    assert grade.number_alerts(item, v("missing"), "식비 규정이 없습니다") == []
    assert grade.number_alerts(item, v("stated", unsure=True), "3만원") == ["판정기가 확신 없음(unsure)"]
