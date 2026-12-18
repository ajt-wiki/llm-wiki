"""기준 라벨 도구(`experiments/eval/calibrate.py`). 가짜 자료만 쓴다 — 실제 판정용 문항은 읽지 않고 `claude -p` 도 부르지 않는다."""
import importlib.util
import json
import sys
from pathlib import Path

import pytest

EVAL = Path(__file__).resolve().parents[2] / "experiments" / "eval"
sys.path.insert(0, str(EVAL))
_spec = importlib.util.spec_from_file_location("eval_calibrate", EVAL / "calibrate.py")
calibrate = importlib.util.module_from_spec(_spec)
sys.modules[_spec.name] = calibrate
_spec.loader.exec_module(calibrate)

KINDS = ["fact", "decision", "schedule", "unanswerable"]
FOLDERS = ["run-4b", "run-9b"]


def _records(n_per=60):
    out = []
    for folder in FOLDERS:
        for kind in KINDS:
            for i in range(n_per // 2):
                out.append({"folder": folder, "id": f"{kind}{i}", "trial": 1, "kind": kind})
    return out


def _prelim(records, every=3):
    return {calibrate.record_key(r): ("wrong" if n % every == 0 else "correct") for n, r in enumerate(records)}


KEYS = [("f", f"X{i}", 1) for i in range(4)]


def _l(label, key=("f", "X", 1), **kw):
    return {"key": list(key), "facts": [], "unsupported": [], "abstained": False, "label": label,
            "labeler": "claude-L1", "resolved": False, **kw}


def test_표본은_검증용에_틀림_후보를_40개_이상_넣는다():
    records = _records()
    prelim = _prelim(records)
    keys = calibrate.sample(records, prelim, n=200)
    parts = calibrate.split_sample(keys)
    assert len(keys) == len(set(keys)) == 200
    assert len(parts["tune"]) == len(parts["validate"]) == 100
    assert sum(prelim[k] == "wrong" for k in parts["validate"]) >= 40


def test_표본은_유형별로_고르고_두_설정에서_뽑는다():
    records = _records()
    keys = calibrate.sample(records, _prelim(records), n=200)
    kinds = {k: sum(k[1].startswith(k_) for k in keys) for k_ in KINDS for k in [None]}  # noqa: F841
    by_kind = [sum(k[1].startswith(kind) for k in keys) for kind in KINDS]
    assert max(by_kind) - min(by_kind) <= 2
    assert {k[0] for k in keys} == set(FOLDERS)


def test_같은_시드면_같은_표본():
    records = _records()
    prelim = _prelim(records)
    assert calibrate.sample(records, prelim, seed=1) == calibrate.sample(records, prelim, seed=1)
    assert calibrate.sample(records, prelim, seed=1) != calibrate.sample(records, prelim, seed=2)


def test_틀림_후보가_모자라면_멈춘다():
    records = _records()
    with pytest.raises(ValueError):
        calibrate.sample(records, _prelim(records, every=1000))


def test_지표_계산():
    labels = [_l("wrong", k) for k in KEYS[:2]] + [_l("correct", k) for k in KEYS[2:]]
    judged = {k: v for k, v in zip(KEYS, ["wrong", "correct", "correct", "wrong"])}
    m = calibrate.metrics(labels, judged)
    assert m["agreement"] == 0.5 and m["wrong_recall"] == 0.5 and m["correct_as_wrong"] == 0.5
    assert m["n"] == 4 and m["n_wrong"] == 2


def test_판정_실패는_불일치로_센다_조정용은_지표에_안_넣는다():
    labels = [_l("wrong", KEYS[0], set="validate"), _l("wrong", KEYS[1], set="tune")]
    m = calibrate.metrics(labels, {KEYS[0]: None, KEYS[1]: "wrong"})
    assert m["n"] == 1 and m["agreement"] == 0 and m["wrong_recall"] == 0


def test_합격_기준():
    assert calibrate.passes({"agreement": 0.95, "wrong_recall": 0.90, "correct_as_wrong": 0.05})
    assert not calibrate.passes({"agreement": 0.96, "wrong_recall": 0.89, "correct_as_wrong": 0.0})
    assert not calibrate.passes({"agreement": 0.96, "wrong_recall": 0.9, "correct_as_wrong": 0.06})
    assert not calibrate.passes({"agreement": float("nan"), "wrong_recall": 1, "correct_as_wrong": 0})


def test_다수결():
    assert calibrate.majority(["wrong", "wrong", "correct"]) == "wrong"
    assert calibrate.majority(["wrong", "correct", "unknown"]) == "unknown"
    assert calibrate.majority(["wrong", None, None]) is None


# --- 익명 내보내기 ------------------------------------------------------------------------------

ITEMS = {
    "T1": {"id": "T1", "kind": "fact", "split": "test", "question": "가짜 질문 하나?",
           "facts": [{"text": "가짜 사실 하나", "evidence": [0]}], "evidence": [{"quote": "가짜 근거 문장"}]},
    "T2": {"id": "T2", "kind": "schedule", "split": "test", "question": "가짜 일정 질문?",
           "facts": [], "evidence": [], "schedule_facts": [{"schedule": "audit", "field": "day"}]},
}
CONTEXT = {"asOf": "2026-12-19", "schedules": {"audit": {"date": "2026-12-19"}}}
RECS = [{"folder": "secret-folder-4b", "id": "T1", "trial": 3, "questionId": "q1", "answer": "가짜 답 1",
         "context": CONTEXT, "preliminary": "wrong", "model": "qwen-secret"},
        {"folder": "secret-folder-9b", "id": "T2", "trial": 1, "questionId": "q2", "answer": "가짜 답 2",
         "context": CONTEXT}]
TRACES = {("secret-folder-4b", "q1"): {"shown": [{"kind": "wiki", "id": "9", "title": "가짜 제목", "body": "가짜 본문"}]},
          ("secret-folder-9b", "q2"): {"shown": []}}
RKEYS = [("secret-folder-4b", "T1", 3), ("secret-folder-9b", "T2", 1)]


def test_내보낸_행에는_폴더_설정_시도_예비판정이_없다():
    rows, mapping = calibrate.export_for_labeling(RKEYS, RECS, TRACES, ITEMS)
    text = json.dumps(rows, ensure_ascii=False)
    for secret in ("secret-folder", "qwen", "preliminary", "wrong", "trial", "T1", "T2", "verdict"):
        assert secret not in text
    assert {frozenset(set(r) - {"schedule_dates"}) for r in rows} == {frozenset({"key", "question", "facts", "answer", "shown", "as_of"})}
    sched = next(r for r in rows if r["question"] == "가짜 일정 질문?")
    assert sched["schedule_dates"] == {"audit": "2026-12-19"} and sched["as_of"] == "2026-12-19"
    plain = next(r for r in rows if r["question"] == "가짜 질문 하나?")
    assert plain["facts"][0]["evidence"] == ["가짜 근거 문장"]
    assert plain["shown"] == [{"title": "가짜 제목", "body": "가짜 본문"}]
    assert "schedule_dates" not in plain


def test_내보내기는_같은_시드면_같은_순서이고_대응표가_원래_키를_돌려준다():
    rows, mapping = calibrate.export_for_labeling(RKEYS, RECS, TRACES, ITEMS)
    rows2, mapping2 = calibrate.export_for_labeling(RKEYS, RECS, TRACES, ITEMS)
    assert rows == rows2 and mapping == mapping2
    assert sorted(map(tuple, mapping.values())) == sorted(RKEYS)


def _label_for(anon, **kw):
    return {"key": anon, "facts": [{"index": 0, "verdict": "stated", "answer_span": "a", "evidence_quote": "q"}],
            "unsupported": [], "abstained": False, "label": "correct", "labeler": "claude-L1", **kw}


def test_가져오기는_익명_키를_원래_키로_되돌린다():
    _, mapping = calibrate.export_for_labeling(RKEYS, RECS, TRACES, ITEMS)
    rows = [_label_for(a) for a in mapping]
    out = calibrate.import_labels(rows, mapping)
    assert sorted(tuple(r["key"]) for r in out) == sorted(RKEYS)
    assert all(r["resolved"] is False for r in out)


@pytest.mark.parametrize("bad", [{"label": "maybe"}, {"labeler": "human"}, {"facts": [{"index": 0, "verdict": "x"}]},
                                 {"abstained": "no"}, {"unsupported": None}])
def test_가져오기는_모양이_어긋난_라벨을_거부한다(bad):
    mapping = {"A0001": ["f", "i", 1]}
    with pytest.raises(ValueError):
        calibrate.import_labels([_label_for("A0001", **bad)], mapping)
    with pytest.raises(ValueError):
        calibrate.import_labels([_label_for("A9999")], mapping)


# --- 합치기 -------------------------------------------------------------------------------------

def _row(key, label, verdicts=("stated",), labeler="claude-L1"):
    return {"key": key, "label": label, "labeler": labeler, "abstained": False, "unsupported": [],
            "facts": [{"index": i, "verdict": v, "answer_span": "", "evidence_quote": ""} for i, v in enumerate(verdicts)]}


def test_엇갈림은_답_라벨과_사실_판정으로_센다():
    l1 = [_row("A1", "correct"), _row("A2", "wrong"), _row("A3", "unknown", ("stated", "missing")), _row("A4", "correct")]
    l2 = [_row("A1", "correct"), _row("A2", "correct"), _row("A3", "unknown", ("stated", "contradicted")),
          _row("A4", "correct")]
    diffs = calibrate.disagreements(l1, l2)
    assert [d["key"] for d in diffs] == ["A2", "A3"]
    assert diffs[0]["label_differs"] and not diffs[0]["fact_differs"]
    assert not diffs[1]["label_differs"] and diffs[1]["fact_differs"] == [1]


def test_L3가_정한_행은_resolved_true():
    l1 = [_row("A1", "correct"), _row("A2", "wrong")]
    l2 = [_row("A1", "correct"), _row("A2", "correct")]
    l3 = [_row("A2", "unknown", labeler="claude-L3")]
    final = {r["key"]: r for r in calibrate.resolve(l1, l2, l3)}
    assert final["A2"]["resolved"] is True and final["A2"]["label"] == "unknown" and final["A2"]["labeler"] == "claude-L3"
    assert final["A1"]["resolved"] is False
    with pytest.raises(ValueError):
        calibrate.resolve(l1, l2, [])
    with pytest.raises(ValueError):
        calibrate.resolve(l1, l2, l3 + [_row("A1", "wrong", labeler="claude-L3")])


def test_판정용_문항은_화면에_개수만_나온다():
    items = {"DEVX": {"split": "dev"}, "TESTSECRET": {"split": "test"}}
    mapping = {"A1": ["f", "DEVX", 1], "A2": ["f", "TESTSECRET", 1], "A3": ["f", "TESTSECRET", 2]}
    diffs = [{"key": k, "label_differs": True, "fact_differs": [], "l1": {}, "l2": {}} for k in mapping]
    text = "\n".join(calibrate.disagreement_summary(diffs, mapping, items))
    assert "TESTSECRET" not in text and "A2" not in text and "A3" not in text
    assert "DEVX" in text and "개발용 1개, 판정용 2개" in text


# --- 검증 파일 ----------------------------------------------------------------------------------

def test_검증_파일은_status를_항상_적는다(tmp_path):
    stats = calibrate.stats
    good = calibrate.validation_row("claude-haiku-5-5", {"agreement": 0.97, "wrong_recall": 0.95,
                                                         "correct_as_wrong": 0.01, "n": 100})
    bad = calibrate.validation_row("claude-haiku-5-5", {"agreement": 0.7, "wrong_recall": 0.5,
                                                        "correct_as_wrong": 0.2, "n": 100})
    assert good["status"] == "통과" and bad["status"] == "검증 미달"
    path = calibrate.write_validation(bad, tmp_path / "v.json")
    data = json.loads(path.read_text(encoding="utf-8"))
    assert tuple(data) == stats.VALIDATION_KEYS and data["status"] == "검증 미달"
    assert stats.judge_validation(data["judge_id"], path)["status"] == "검증 미달"
    with pytest.raises(ValueError):
        calibrate.write_validation({k: v for k, v in good.items() if k != "status"}, tmp_path / "w.json")
