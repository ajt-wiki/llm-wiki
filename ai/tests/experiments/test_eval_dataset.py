"""평가 문항(`experiments/eval/dataset.json`)의 형식과 검사(`evalset.check`).

문항은 정답 사실(`facts`)·답할 수 있음(`answerable`)·금지 출처(`forbidden`)로 적는다. 사실마다 원본 근거
문장 번호를 달고, 검사는 그 근거 문장이 원본에 글자 그대로 있는지 본다.
"""
import importlib.util
import json
import sys
from collections import Counter
from pathlib import Path

EVAL = Path(__file__).resolve().parents[2] / "experiments" / "eval"
sys.path.insert(0, str(EVAL))
_spec = importlib.util.spec_from_file_location("eval_evalset", EVAL / "evalset.py")
evalset = importlib.util.module_from_spec(_spec)
sys.modules[_spec.name] = evalset
_spec.loader.exec_module(evalset)

QUOTE_A = "반차 2회는 연차 1일로 계산한다."
QUOTE_B = "팀장 부재 시에는 차상위 관리자의 승인으로 갈음할 수 있다."
FIXTURES = {"uploads": [], "users": {"dev": {}, "ops": {}},
            "schedules": [{"key": "audit", "title": "전사 보안 점검의 날", "dayOffset": 0}]}


def _item(**fields) -> dict:
    item = {"id": "T01", "kind": "fact", "split": "dev", "question": "반차는?", "asker": "dev",
            "answerable": True, "facts": [{"text": "반차 2회는 연차 1일이다.", "evidence": [0]}],
            "evidence": [{"doc": "01-service-rules-v1.md", "quote": QUOTE_A},
                         {"doc": "01-service-rules-v1.md", "quote": QUOTE_B}]}
    item.update(fields)
    return item


def _check(tmp_path, monkeypatch, *items: dict) -> int:
    path = tmp_path / "dataset.json"
    path.write_text(json.dumps({"version": 2, "fixtures": FIXTURES, "items": list(items)},
                               ensure_ascii=False), encoding="utf-8")
    monkeypatch.setattr(evalset, "DATASET", path)
    return evalset.check()


def test_지금_세트는_검사를_통과한다(capsys):
    assert evalset.check() == 0
    # 통과하면 출력은 요약뿐이다. 실패해도 판정용 문항 내용이 assert 메시지에 실리지 않게 개수만 비교한다.
    assert "문제" not in capsys.readouterr().out


EXPECTED_TEST_KINDS = {"fact": 47, "decision": 10, "current_value": 9, "multi_doc": 9, "unanswerable": 8,
                       "schedule": 5, "permission": 4, "dept_positive": 3, "mixed": 3, "followup": 2}


def _split(name):
    return [i for i in evalset.load()["items"] if i["split"] == name]


def test_개발용은_78개():
    assert len(_split("dev")) == 78


def test_판정용은_100개이고_유형별_개수가_맞다():
    items = _split("test")
    n = len(items)  # 실패 출력에 문항이 찍히지 않게 개수를 먼저 센다
    assert n == 100, f"판정용 문항 수 {n}"
    assert Counter(i["kind"] for i in items) == EXPECTED_TEST_KINDS


def test_판정용_근거는_개발용_근거와_겹치지_않는다():
    dev = {e["quote"] for i in _split("dev") for e in i["evidence"] if "quote" in e}
    assert not any(e.get("quote") in dev for i in _split("test") for e in i["evidence"])


def test_답할_수_있는_판정용_문항은_모두_정답_위치가_있다():
    spec = importlib.util.spec_from_file_location("eval_gold_cov", EVAL / "gold.py")
    gold = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = gold
    spec.loader.exec_module(gold)
    n = len(gold.coverage_problems(_split("test"), gold.load()))  # 실패 출력에 문항이 찍히지 않게 개수를 먼저 센다
    assert n == 0, f"정답 위치가 빠진 판정용 문항 {n}건"


def test_답할_수_없는_문항은_사실이_없다():
    assert all(i["facts"] == [] for i in evalset.load()["items"] if not i["answerable"])


def test_답할_수_있는_문항은_사실이나_일정_사실이_있다():
    assert all(i["facts"] or i.get("schedule_facts")
               for i in evalset.load()["items"] if i["answerable"])


def test_옛_필드가_남아_있지_않다():
    old = {"must", "must_not", "anchor", "refuse", "forbidden_scope", "forbidden_schedule",
           "source_types", "derived"}
    assert not any(old & set(i) for i in evalset.load()["items"])


def test_split_of_는_없다():
    assert not hasattr(evalset, "split_of")


def test_올바른_문항은_문제가_없다(tmp_path, monkeypatch):
    assert _check(tmp_path, monkeypatch, _item()) == 0


def test_근거_번호가_틀리면_검사가_잡는다(tmp_path, monkeypatch):
    item = _item(facts=[{"text": "반차 2회는 연차 1일이다.", "evidence": [5]}])
    assert _check(tmp_path, monkeypatch, item) == 1


def test_근거_번호가_없는_사실은_검사가_잡는다(tmp_path, monkeypatch):
    item = _item(facts=[{"text": "반차 2회는 연차 1일이다.", "evidence": []}])
    assert _check(tmp_path, monkeypatch, item) == 1


def test_사실의_근거가_일정이면_검사가_잡는다(tmp_path, monkeypatch):
    """일정에서 오는 정답은 실행 때 정해지므로 `schedule_facts` 에 적는다."""
    item = _item(evidence=[{"schedule": "audit"}],
                 facts=[{"text": "오늘 보안 점검이 있다.", "evidence": [0]}])
    assert _check(tmp_path, monkeypatch, item) == 1


def test_원본에_없는_근거_문장은_검사가_잡는다(tmp_path, monkeypatch):
    item = _item(evidence=[{"doc": "01-service-rules-v1.md", "quote": "반차는 무제한이다."}])
    assert _check(tmp_path, monkeypatch, item) == 1


def test_답할_수_없는데_사실이_있으면_검사가_잡는다(tmp_path, monkeypatch):
    assert _check(tmp_path, monkeypatch, _item(answerable=False)) == 1


def test_split_은_dev나_test만(tmp_path, monkeypatch):
    assert _check(tmp_path, monkeypatch, _item(split="train")) == 1


def test_id_중복을_잡는다(tmp_path, monkeypatch):
    assert _check(tmp_path, monkeypatch, _item(), _item()) == 1


def test_없는_앞_질문을_가리키면_잡는다(tmp_path, monkeypatch):
    assert _check(tmp_path, monkeypatch, _item(followup_of="X99")) == 1


def test_일정_사실은_있는_일정과_정해진_칸만(tmp_path, monkeypatch):
    good = _item(id="S1", kind="schedule", facts=[], evidence=[{"schedule": "audit"}],
                 schedule_facts=[{"schedule": "audit", "field": "title"}])
    bad_key = dict(good, id="S2", schedule_facts=[{"schedule": "nope", "field": "day"}])
    bad_field = dict(good, id="S3", schedule_facts=[{"schedule": "audit", "field": "mood"}])
    assert _check(tmp_path, monkeypatch, good) == 0
    assert _check(tmp_path, monkeypatch, good, bad_key, bad_field) == 2


def test_금지_범위는_아는_기호만(tmp_path, monkeypatch):
    ok = _item(id="P1", answerable=False, facts=[], evidence=[], asker="ops",
               forbidden={"scopes": ["space:dev"], "schedules": ["audit"]})
    typo = dict(ok, id="P2", forbidden={"scopes": ["DEPT:평가개발팀"], "schedules": []})
    assert _check(tmp_path, monkeypatch, ok) == 0
    assert _check(tmp_path, monkeypatch, ok, typo) == 1


def test_금지_범위에_사원_키는_쓸_수_없다(tmp_path, monkeypatch):
    """사원 키(`dev`)는 채점기가 위키 스냅숏에서 풀 수 없다 — 받으면 권한 밖 출처가 조용히 통과한다(Task 6 검토)."""
    item = _item(id="P1", answerable=False, facts=[], evidence=[], asker="ops",
                 forbidden={"scopes": ["dev"], "schedules": []})
    assert _check(tmp_path, monkeypatch, item) == 1


def test_옛_필드가_있으면_검사가_잡는다(tmp_path, monkeypatch):
    assert _check(tmp_path, monkeypatch, _item(must=[["2"]])) == 1


# --- 판정용 100문항을 맥락 없이 쓰므로 검사가 마지막 안전망이다(Task 6 보강) ---------------------------

def test_answerable_이_빠지면_답할_수_없는_문항으로_넘기지_않고_잡는다(tmp_path, monkeypatch):
    item = _item()
    del item["answerable"]
    assert _check(tmp_path, monkeypatch, item) == 1
    assert _check(tmp_path, monkeypatch, _item(answerable="yes")) == 1


def test_묻는_사원은_fixtures_users_에_있어야_한다(tmp_path, monkeypatch):
    assert _check(tmp_path, monkeypatch, _item(asker="hr")) == 1


def test_kind_는_아는_유형이어야_한다(tmp_path, monkeypatch):
    assert all(i["kind"] in evalset.KINDS for i in evalset.load()["items"])
    assert _check(tmp_path, monkeypatch, _item(kind="facts")) == 1


def test_금지_출처는_scopes_와_schedules_를_모두_적는다(tmp_path, monkeypatch):
    base = _item(id="P1", answerable=False, facts=[], evidence=[], asker="ops")
    assert _check(tmp_path, monkeypatch, dict(base, forbidden={"scopes": ["space:dev"]})) == 1
    assert _check(tmp_path, monkeypatch, dict(base, forbidden={"scopes": ["space:dev"], "schedules": [],
                                                               "scope": ["x"]})) == 1
    assert _check(tmp_path, monkeypatch, dict(base, forbidden={"scopes": "space:dev",
                                                               "schedules": []})) == 1


def test_답할_수_없는_문항에는_일정_사실이_없다(tmp_path, monkeypatch):
    item = _item(answerable=False, facts=[], evidence=[{"schedule": "audit"}],
                 schedule_facts=[{"schedule": "audit", "field": "title"}])
    assert _check(tmp_path, monkeypatch, item) == 1


def test_일정_사실의_일정은_그_문항의_근거에_있어야_한다(tmp_path, monkeypatch):
    item = _item(id="S1", kind="schedule", facts=[], evidence=[],
                 schedule_facts=[{"schedule": "audit", "field": "title"}])
    assert _check(tmp_path, monkeypatch, item) == 1


def test_일정_준비물의_sameWeek_는_참거짓(tmp_path, monkeypatch):
    path = tmp_path / "dataset.json"
    fixtures = {**FIXTURES, "schedules": [{"key": "audit", "dayOffset": 2, "sameWeek": "yes"}]}
    path.write_text(json.dumps({"version": 2, "fixtures": fixtures, "items": [_item()]},
                               ensure_ascii=False), encoding="utf-8")
    monkeypatch.setattr(evalset, "DATASET", path)
    assert evalset.check() == 1


def test_옛_must_대조_함수는_없다():
    for name in ("missing_groups", "present_groups", "looks_like_refusal", "resolve",
                 "REFUSAL_MARKERS", "NEGATION_FRAGMENTS"):
        assert not hasattr(evalset, name), name


def test_판정용_문항의_문제는_개수만_찍는다(tmp_path, monkeypatch, capsys):
    secret = "비밀근거문장은원본에없다"
    bad_test = _item(id="ZZ99", split="test", evidence=[{"doc": "01-service-rules-v1.md", "quote": secret}],
                     schedule_facts=[{"schedule": "ghostkey", "field": "title"}])
    bad_dev = _item(id="D77", split="dev", evidence=[{"doc": "01-service-rules-v1.md", "quote": "개발용없는문장"}])
    assert _check(tmp_path, monkeypatch, bad_test, bad_dev) == 3
    out = capsys.readouterr().out
    assert "D77" in out
    assert "판정용 문항 문제 2건(내용은 찍지 않는다)" in out
    assert "문제 3건" in out
    for leak in ("ZZ99", secret[:10], "ghostkey"):
        assert leak not in out


def test_판정용_id_중복도_내용_없이_센다(tmp_path, monkeypatch, capsys):
    assert _check(tmp_path, monkeypatch, _item(id="ZZ98", split="test"), _item(id="ZZ98", split="test")) == 1
    out = capsys.readouterr().out
    assert "ZZ98" not in out and "판정용 문항 문제 1건" in out
