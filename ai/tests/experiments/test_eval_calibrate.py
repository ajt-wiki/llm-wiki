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


def test_표본은_쪽마다_유형별로_고르고_두_설정에서_뽑고_문항은_한_쪽에만():
    records = _records()
    keys = calibrate.sample(records, _prelim(records), n=200)
    parts = calibrate.split_sample(keys)
    for side in ("tune", "validate"):
        counts = [sum(k[1].startswith(kind) for k in parts[side]) for kind in KINDS]
        assert all(abs(c - 100 / len(KINDS)) <= 1 for c in counts), (side, counts)
        assert {k[0] for k in parts[side]} == set(FOLDERS)
    assert {k[1] for k in parts["tune"]}.isdisjoint({k[1] for k in parts["validate"]})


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
    assert {frozenset(set(r) - {"schedule_dates", "no_facts_note"}) for r in rows} == {frozenset({"key", "question", "facts", "answer", "shown", "as_of"})}
    sched = next(r for r in rows if r["question"] == "가짜 일정 질문?")
    assert sched["schedule_dates"] == {"audit": "2026-12-19"} and sched["as_of"] == "2026-12-19"
    plain = next(r for r in rows if r["question"] == "가짜 질문 하나?")
    assert plain["facts"][0]["evidence"] == ["가짜 근거 문장"]
    assert plain["shown"] == [{"type": "위키", "title": "가짜 제목", "body": "가짜 본문"}]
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
    assert "DEVX" not in text          # 조정용 표본인지 모르면 id 를 찍지 않는다
    sets = {("f", "DEVX", 1): "tune", ("f", "TESTSECRET", 1): "validate", ("f", "TESTSECRET", 2): "tune"}
    text = "\n".join(calibrate.disagreement_summary(diffs, mapping, items, sets))
    assert "DEVX" in text and "TESTSECRET" not in text and "개발용 1개, 판정용 2개" in text
    text = "\n".join(calibrate.disagreement_summary(diffs, mapping, items, {("f", "DEVX", 1): "validate"}))
    assert "DEVX" not in text          # 검증용 표본의 개발용 문항도 id 를 찍지 않는다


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


def test_다수결_판정기는_따로_id를_가져_한_번_판정_조회와_맞지_않는다(tmp_path):
    jid = calibrate.judge.judge_id("claude-haiku-5-5")
    row = calibrate.validation_row("m 3회 다수결", {"agreement": 1, "wrong_recall": 1, "correct_as_wrong": 0, "n": 100},
                                   judge_id=calibrate.majority_judge_id("claude-haiku-5-5", 3))
    path = calibrate.write_validation(row, tmp_path / "v.json")
    assert row["judge_id"] == jid + "|maj3"
    assert calibrate.stats.judge_validation(jid, path) is None
    assert calibrate.stats.judge_validation(jid + "|maj3", path)["status"] == "통과"


def test_판정_실패나_표본_크기_어긋남은_검증_파일을_쓰지_못하게_한다():
    ok = {"n": 100, "n_wrong": 40, "judge_failed": 0}
    assert calibrate.validation_problems(ok) == []
    assert "판정 미완 2건 — 다시 실행" in calibrate.validation_problems({**ok, "judge_failed": 2})
    assert len(calibrate.validation_problems({**ok, "n": 99, "n_wrong": 39})) == 2


def test_write_validation_명령은_판정_미완이면_거부한다(tmp_path, monkeypatch):
    monkeypatch.setattr(calibrate, "LABELS_DIR", tmp_path)
    monkeypatch.setattr(calibrate.stats, "VALIDATION_PATH", tmp_path / "judge-validation.json")
    (tmp_path / "validation-m.json").write_text(json.dumps(
        {"n": 100, "n_wrong": 50, "judge_failed": 3, "agreement": 0, "wrong_recall": 0, "correct_as_wrong": 1}))
    args = type("A", (), {"model": "m", "majority": 1})()
    assert calibrate.cmd_write_validation(args) == 1
    assert not (tmp_path / "judge-validation.json").exists()


def test_다수결은_회차별_실패_수를_돌려준다(monkeypatch):
    calls = iter([{("f", "a", 1): "wrong", ("f", "b", 1): None}, {("f", "a", 1): "wrong", ("f", "b", 1): "correct"},
                  {("f", "a", 1): None, ("f", "b", 1): "correct"}])
    monkeypatch.setattr(calibrate, "judge_labels", lambda *a, **k: next(calls))
    recs = [{"folder": "f", "id": "a", "trial": 1}, {"folder": "f", "id": "b", "trial": 1}]
    labels, fails = calibrate.judge_labels_majority(recs, {}, model="m", cache=Path("x.jsonl"))
    assert fails == [1, 0, 1] and labels[("f", "b", 1)] == "correct" and labels[("f", "a", 1)] == "wrong"


def test_사실이_없는_문항과_자료_종류_표시():
    items = {"U": {"id": "U", "kind": "unanswerable", "split": "test", "question": "q?", "facts": [], "evidence": []}}
    recs = [{"folder": "f", "id": "U", "trial": 1, "questionId": "q", "answer": "a", "context": CONTEXT}]
    traces = {("f", "q"): {"shown": [{"kind": "wiki", "id": "9", "title": "t", "body": "b"}]}}
    rows, _ = calibrate.export_for_labeling([("f", "U", 1)], recs, traces, items)
    assert rows[0]["facts"] == [] and "자료로 답할 수 없는 질문" in rows[0]["no_facts_note"]
    assert "no_facts_note" not in calibrate.export_for_labeling(RKEYS[:1], RECS, TRACES, ITEMS)[0][0]
    out = calibrate.import_labels([{**_label_for("A0001"), "facts": []}], {"A0001": ["f", "U", 1]})
    assert out[0]["facts"] == []
    assert rows[0]["shown"] == [{"type": "위키", "title": "t", "body": "b"}]


# --- 사실 번호 검사(합치기·가져오기) ------------------------------------------------------------

_DEV = [i for i in calibrate.evalset.load()["items"] if i["split"] == "dev"]
NOFACT = next(i for i in _DEV if calibrate.judge.fact_count(i) == 0)
WITHFACT = next(i for i in _DEV if calibrate.judge.fact_count(i) >= 2)
N = calibrate.judge.fact_count(WITHFACT)
MAP = {"A1": ["f", NOFACT["id"], 1], "A2": ["f", WITHFACT["id"], 1]}


def _full(key, n, label="correct", **kw):
    return {**_row(key, label, ("stated",) * n), **kw}


def _write(path, rows):
    path.write_text("".join(json.dumps(r, ensure_ascii=False) + "\n" for r in rows), encoding="utf-8")


def _merge_args(tmp_path, l1, l2, l3=None):
    for name, rows in (("l1", l1), ("l2", l2), ("l3", l3)):
        if rows is not None:
            _write(tmp_path / f"{name}.jsonl", rows)
    (tmp_path / "map.json").write_text(json.dumps(MAP))
    return type("A", (), {"l1": str(tmp_path / "l1.jsonl"), "l2": str(tmp_path / "l2.jsonl"),
                          "l3": str(tmp_path / "l3.jsonl") if l3 is not None else None,
                          "map": str(tmp_path / "map.json"), "disagreements": str(tmp_path / "d.jsonl"),
                          "out": str(tmp_path / "out.jsonl")})()


def _good():
    return [_full("A1", 0), _full("A2", N)]


def test_합치기는_정상_라벨을_받는다(tmp_path):
    assert calibrate.cmd_merge(_merge_args(tmp_path, _good(), _good())) == 0


@pytest.mark.parametrize("which", ["l1", "l2", "l3"])
@pytest.mark.parametrize("bad", [[_full("A1", 1), _full("A2", N)], [_full("A1", 0), _full("A2", N - 1)],
                                 [_full("A1", 0), _full("A2", N + 1)]])
def test_합치기는_사실_번호가_어긋난_라벨을_쓰기_전에_거부한다(tmp_path, which, bad):
    rows = {"l1": _good(), "l2": _good(), "l3": _good()}
    rows[which] = bad
    args = _merge_args(tmp_path, rows["l1"], rows["l2"], rows["l3"])
    with pytest.raises(ValueError) as e:
        calibrate.cmd_merge(args)
    assert "A1" in str(e.value) or "A2" in str(e.value)
    assert NOFACT["question"] not in str(e.value) and WITHFACT["question"] not in str(e.value)
    assert not (tmp_path / "d.jsonl").exists() and not (tmp_path / "out.jsonl").exists()


def test_가져오기는_사실_없는_문항에_facts가_있으면_거부한다(tmp_path, monkeypatch):
    sample = tmp_path / "sample.json"
    sample.write_text(json.dumps({"tune": [MAP["A1"], MAP["A2"]], "validate": []}))
    monkeypatch.setattr(calibrate, "SAMPLE_PATH", sample)
    (tmp_path / "map.json").write_text(json.dumps(MAP))
    args = type("A", (), {"labels": str(tmp_path / "m.jsonl"), "map": str(tmp_path / "map.json"),
                          "out": str(tmp_path / "labels.jsonl")})()
    _write(tmp_path / "m.jsonl", [_label_for("A1"), _full("A2", N)])
    with pytest.raises(ValueError):
        calibrate.cmd_import(args)
    assert not (tmp_path / "labels.jsonl").exists()


def test_위키에_없는_사실을_묻는_문항은_표본에서_뺀다():
    records = _records(100)
    bad = [{**r, "answerable": True, "answerable_in_wiki": False} for r in records[:5]]
    fine = [{**r, "answerable": False, "answerable_in_wiki": False} for r in records[5:10]]  # 답할 수 없는 문항은 그대로
    rest = records[10:]
    allrec = bad + fine + rest
    keys = calibrate.sample(allrec, _prelim(allrec), n=200)
    assert not {calibrate.record_key(r) for r in bad} & set(keys)
    assert sum(calibrate.excluded_from_sample(r) for r in allrec) == 5
