"""실제 구성 안정성 측정 도구(`experiments/stability/`)의 순수 함수.

측정 자체는 docker compose 로 띄운 Spring·DB·AI·nginx 에서 한다(설계 §8). 여기서는 그
판정에 쓰이는 규칙 — 멈춤 규칙, 결과 집계, 로그 파싱, 큰 문서 만들기, 사례 목록 — 만 고정한다.
"""
import importlib.util
import json
import sys
from pathlib import Path

import pytest

STABILITY = Path(__file__).resolve().parents[2] / "experiments" / "stability"
AI_ROOT = STABILITY.parents[1]


def _load(name: str):
    """측정 스크립트를 경로로 읽는다. `run` 같은 흔한 이름을 sys.path 에 올리지 않으려고
    `stability_` 접두사를 붙인 모듈 이름으로 등록한다."""
    spec = importlib.util.spec_from_file_location(f"stability_{name}", STABILITY / f"{name}.py")
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    spec.loader.exec_module(module)
    return module


_proxy = _load("hang_proxy")
should_hang = _proxy.should_hang
scope_of_request = _proxy.scope_of_request
build_big_document = _load("make_docs").build_big_document
_run = _load("run")
arrival_spread_seconds = _run.arrival_spread_seconds
case_table = _run.case_table
compare_table = _run.compare_table
expand_documents = _run.expand_documents
failure_stage_of = _run.failure_stage_of
first_call_arrivals = _run.first_call_arrivals
judge_overlap = _run.judge_overlap
parse_usage = _run.parse_usage
usage_job_ids = _run.usage_job_ids
pick_wiki = _run.pick_wiki
split_scopes = _run.split_scopes
summarize = _run.summarize


# --- 멈춤 규칙 ---------------------------------------------------------------

def test_should_hang_none_never_hangs():
    assert should_hang("none", 1) is False


def test_should_hang_all_always_hangs():
    assert should_hang("all", 5) is True


def test_should_hang_nth_hangs_only_that_call():
    assert should_hang("nth:2", 2) is True
    assert should_hang("nth:2", 3) is False
    assert should_hang("nth:2", 1) is False


@pytest.mark.parametrize("rule", ["", "nth:", "nth:0", "nth:x", "some"])
def test_should_hang_rejects_unknown_rule(rule):
    with pytest.raises(ValueError):
        should_hang(rule, 1)


# --- 호출을 낸 범위 ------------------------------------------------------------

def _body(content) -> bytes:
    return json.dumps({"model": "m", "system": "범위 `X` 는 시스템 프롬프트에 없다",
                       "messages": [{"role": "user", "content": content},
                                    {"role": "assistant", "content": "범위 `ZZ`"}]},
                      ensure_ascii=True).encode()


def test_scope_of_request_reads_scope_from_user_instruction():
    assert scope_of_request(_body("그다음 범위 `D7`에서 원본문서 `a.md` 1건을")) == "D7"


def test_scope_of_request_reads_text_blocks():
    blocks = [{"type": "text", "text": "범위 `ALL`의 페이지"}]

    assert scope_of_request(_body(blocks)) == "ALL"


def test_scope_of_request_none_without_scope_or_json():
    assert scope_of_request(_body("요약해 줘")) is None
    assert scope_of_request(b"not json") is None
    assert scope_of_request(b"[]") is None


def test_first_call_arrivals_keeps_earliest_per_scope_and_skips_unknown():
    entries = [
        {"arrived_at": "2026-12-07T00:00:05.000+00:00", "scope": "D1"},
        {"arrived_at": "2026-12-07T00:00:01.000+00:00", "scope": None},
        {"arrived_at": "2026-12-07T00:00:02.000+00:00", "scope": "D1"},
        {"arrived_at": "2026-12-07T00:10:02.500+00:00", "scope": "D2"},
    ]

    arrivals = first_call_arrivals(entries)

    assert arrivals == {"D1": "2026-12-07T00:00:02.000+00:00",
                        "D2": "2026-12-07T00:10:02.500+00:00"}
    assert arrival_spread_seconds(arrivals) == 600.5


def test_arrival_spread_needs_two_scopes():
    assert arrival_spread_seconds({"D1": "2026-12-07T00:00:02.000+00:00"}) is None
    assert arrival_spread_seconds({}) is None


# --- 결과 집계 ---------------------------------------------------------------

def _result(case, group, ok, stage=None, elapsed=10.0):
    return {"case": case, "group": group, "label": "after", "ok": ok,
            "failureStage": stage, "httpStatus": 202, "elapsedSeconds": elapsed,
            "turns": None, "inputTokens": None, "outputTokens": None,
            "cacheReadTokens": None}


def test_summarize_counts_ok_fail_and_stages_per_group():
    results = [
        _result("upload-01", "upload", True, elapsed=10.0),
        _result("upload-02", "upload", True, elapsed=30.0),
        _result("upload-03", "upload", False, "lint_failed", elapsed=20.0),
    ]

    summary = summarize(results)

    assert summary["upload"]["ok"] == 2
    assert summary["upload"]["fail"] == 1
    assert summary["upload"]["stages"] == {"lint_failed": 1}
    assert summary["upload"]["medianElapsedSeconds"] == 20.0


def test_summarize_keeps_groups_apart_and_handles_missing_elapsed():
    results = [
        _result("hang-all", "hang", False, "agent_failed", elapsed=None),
        _result("edit-merge", "edit", True, elapsed=5.0),
    ]

    summary = summarize(results)

    assert summary["hang"] == {"ok": 0, "fail": 1, "stages": {"agent_failed": 1},
                               "medianElapsedSeconds": None}
    assert summary["edit"]["ok"] == 1


def test_compare_table_lists_both_labels_per_group():
    before = summarize([_result("upload-01", "upload", False, "lint_failed")])
    after = summarize([_result("upload-01", "upload", True)])

    table = compare_table({"before": before, "after": after})

    lines = table.splitlines()
    assert lines[0].startswith("| 묶음 |")
    assert "before" in lines[0] and "after" in lines[0]
    row = next(line for line in lines if line.startswith("| upload |"))
    assert "0/1" in row and "1/1" in row
    assert "lint_failed 1" in row


def test_case_table_shows_each_label_per_case():
    before = [_result("hang-all", "hang", False, "agent_failed", elapsed=600.0)]
    after = [dict(_result("hang-all", "hang", False, "agent_failed", elapsed=170.0), turns=1)]

    table = case_table({"before": before, "after": after})

    row = next(line for line in table.splitlines() if line.startswith("| hang-all |"))
    assert "실패(agent_failed)" in row
    assert "600s" in row and "170s" in row


# --- AI 컨테이너 로그에서 사용량 읽기 -----------------------------------------

LOG = """\
ai-1  | INFO:     172.18.0.4:51234 - "POST /internal/v1/wiki-transformations HTTP/1.1" 200 OK
ai-1  | INFO agent_runtime.deep_agents: deepagents usage job=7 turns=12 input=258825 output=11442 cache_read=1000 cache_creation=0 tool_calls=14 elapsed=231.9s
ai-1  | INFO agent_runtime.deep_agents: deepagents usage job=8 turns=3 input=100 output=10 cache_read=0 cache_creation=0 tool_calls=2 elapsed=9.0s
ai-1  | INFO agent_runtime.deep_agents: deepagents usage job=7 turns=4 input=1000 output=100 cache_read=50 cache_creation=0 tool_calls=3 elapsed=20.0s
ai-1  | INFO agent_runtime.deep_agents: deepagents usage job=req-abc turns=6 input=500 output=40 cache_read=0 cache_creation=0 tool_calls=5 elapsed=30.0s
"""


def test_parse_usage_sums_lines_of_the_given_jobs():
    usage = parse_usage(LOG, job_ids={"7"})

    assert usage == {"turns": 16, "inputTokens": 259825, "outputTokens": 11542,
                     "cacheReadTokens": 1050}


def test_parse_usage_edit_runs_match_request_ids():
    usage = parse_usage(LOG, job_ids=None, edit_runs=True)

    assert usage["turns"] == 6
    assert usage["inputTokens"] == 500


def test_parse_usage_skips_edit_runs_logged_before_the_case_started():
    # 연달아 돈 앞 수정 사례의 줄이 로그 기간 여유(5초) 안에 들어와도 더하지 않는다.
    earlier = "deepagents usage job=req-old turns=9 input=900 output=90 tool_calls=1 elapsed=1.0s\n"
    already = frozenset(usage_job_ids(earlier))

    usage = parse_usage(earlier + LOG, job_ids=None, edit_runs=True, exclude=already)

    assert already == {"req-old"}
    assert usage["turns"] == 6
    assert usage["inputTokens"] == 500


def test_parse_usage_with_only_earlier_edit_runs_is_all_null():
    earlier = "deepagents usage job=req-old turns=9 input=900 output=90 tool_calls=1 elapsed=1.0s\n"

    usage = parse_usage(earlier, job_ids=None, edit_runs=True,
                        exclude=frozenset(usage_job_ids(earlier)))

    assert usage["turns"] is None


def test_parse_usage_without_line_is_all_null():
    usage = parse_usage("ai-1  | nothing here\n", job_ids={"7"})

    assert usage == {"turns": None, "inputTokens": None, "outputTokens": None,
                     "cacheReadTokens": None}


def test_parse_usage_missing_field_is_null():
    log = "deepagents usage job=7 turns=2 input=10 output=3 tool_calls=1 elapsed=1.0s\n"

    usage = parse_usage(log, job_ids={"7"})

    assert usage["turns"] == 2
    assert usage["cacheReadTokens"] is None


# --- AI 작업 상태에서 실패 단계 고르기 ----------------------------------------

def test_failure_stage_of_completed_job_is_none():
    job = {"status": "completed",
           "documentResults": [{"status": "completed", "failureStage": None}]}

    assert failure_stage_of(job) is None


def test_failure_stage_of_failed_job_uses_first_document_stage():
    job = {"status": "failed", "documentResults": [
        {"status": "completed", "failureStage": None},
        {"status": "failed", "failureStage": "lint_failed"},
    ]}

    assert failure_stage_of(job) == "lint_failed"


def test_failure_stage_of_failed_job_without_stage():
    assert failure_stage_of({"status": "failed", "documentResults": []}) == "job_failed"
    assert failure_stage_of({"status": "cancelled", "documentResults": []}) == "job_cancelled"


# --- 업로드 중 수정 판정 -----------------------------------------------------

def _edit_step(ok, stage=None, status=200):
    return {"kind": "edit", "ok": ok, "failureStage": stage, "httpStatus": status,
            "elapsedSeconds": 30.0}


def test_judge_overlap_passes_when_upload_still_processing():
    edit = judge_overlap(_edit_step(True), "processing")

    assert edit["ok"] is True
    assert edit["uploadStatusAtEditEnd"] == "processing"


def test_judge_overlap_fails_when_upload_already_finished():
    edit = judge_overlap(_edit_step(True), "completed")

    assert edit["ok"] is False
    assert edit["failureStage"] == "upload_not_processing"


def test_judge_overlap_keeps_edit_failure_stage():
    edit = judge_overlap(_edit_step(False, "http_504", 504), "processing")

    assert edit["ok"] is False
    assert edit["failureStage"] == "http_504"


def test_to_result_ignores_seed_and_background_steps():
    case = {"id": "edit-during-upload", "group": "edit-during-upload"}
    steps = [
        {"kind": "seed", "ok": False, "failureStage": "lint_failed", "httpStatus": 202},
        {"kind": "background", "ok": False, "failureStage": "lint_failed", "httpStatus": 202,
         "_started": 1.0},
        judge_overlap(_edit_step(True), "processing"),
    ]

    result = _run.to_result(case, "after", steps, {"turns": None}, 40.0)

    assert result["ok"] is True
    assert result["failureStage"] is None
    assert result["httpStatus"] == 200
    assert all("_started" not in step for step in result["steps"])


# --- 수정 대상 위키 고르기 ----------------------------------------------------

WIKIS = [
    {"wikiId": "3", "title": "출장비 정산 규정"},
    {"wikiId": "4", "title": "연차"},
    {"wikiId": "5", "title": "연차 및 반차 사용 기준"},
]


def test_pick_wiki_prefers_exact_title():
    assert pick_wiki(WIKIS, "연차")["wikiId"] == "4"


def test_pick_wiki_falls_back_to_substring():
    assert pick_wiki(WIKIS, "출장비")["wikiId"] == "3"


def test_pick_wiki_none_when_absent():
    assert pick_wiki(WIKIS, "정보보안") is None


# --- 범위와 문서 목록 ---------------------------------------------------------

def test_split_scopes_single_scope_applies_to_every_document():
    assert split_scopes("ALL", 2) == ["ALL", "ALL"]


def test_split_scopes_one_scope_per_document():
    assert split_scopes("ALL,DEPT:측정B", 2) == ["ALL", "DEPT:측정B"]


def test_split_scopes_rejects_count_mismatch():
    with pytest.raises(ValueError):
        split_scopes("ALL,DEPT:측정B", 3)


def test_expand_documents_expands_globs_in_order(tmp_path):
    (tmp_path / "b.md").write_text("b")
    (tmp_path / "a.md").write_text("a")
    (tmp_path / "z.md").write_text("z")

    paths = expand_documents(["*.md", "z.md"], root=tmp_path)

    assert [p.name for p in paths] == ["a.md", "b.md", "z.md", "z.md"]


def test_expand_documents_missing_file_raises(tmp_path):
    with pytest.raises(FileNotFoundError):
        expand_documents(["nope.md"], root=tmp_path)


# --- 큰 문서 -----------------------------------------------------------------

def test_build_big_document_stops_at_paragraph_boundary_under_target():
    texts = ["# A\n\n" + "가" * 100, "# B\n\n" + "나" * 100, "# C\n\n" + "다" * 100]

    doc = build_big_document(texts, target_bytes=700)

    size = len(doc.encode("utf-8"))
    assert size <= 700
    assert doc.startswith("# A")
    assert doc.endswith("\n")
    assert "다" * 100 not in doc


def test_build_big_document_repeats_sources_when_target_exceeds_total():
    texts = ["# A\n\n" + "가" * 10]

    doc = build_big_document(texts, target_bytes=200)

    assert doc.count("# A") > 1
    assert len(doc.encode("utf-8")) <= 200


# --- 사례 목록 ---------------------------------------------------------------

CASES = json.loads((STABILITY / "cases.json").read_text(encoding="utf-8"))
GROUPS = {"upload", "big", "many-wikis", "edit", "edit-during-upload", "hang",
          "hang-parallel"}


def test_cases_have_the_planned_shape():
    keys = {"id", "group", "scopeKey", "documents", "edit", "proxy", "paid"}
    for case in CASES:
        assert set(case) == keys, case["id"]
        assert case["group"] in GROUPS
        should_hang(case["proxy"]["hang"], 1)  # 규칙이 유효해야 한다
    ids = [case["id"] for case in CASES]
    assert len(ids) == len(set(ids))


def test_cases_cover_every_group_with_planned_counts():
    by_group = {}
    for case in CASES:
        by_group.setdefault(case["group"], []).append(case)

    assert len(by_group["upload"]) == 10  # 8건 + 개정 문서 재업로드 + 다른 범위 동시 업로드
    assert len(by_group["big"]) == 2
    assert len(by_group["many-wikis"]) == 1
    assert len(by_group["edit"]) == 5
    assert len(by_group["edit-during-upload"]) == 1
    assert sorted(c["proxy"]["hang"] for c in by_group["hang"]) == ["all", "nth:1"]
    assert [c["proxy"]["hang"] for c in by_group["hang-parallel"]] == ["all"]


def test_hang_parallel_scopes_is_free_and_uses_two_scopes():
    case = next(c for c in CASES if c["group"] == "hang-parallel")

    scopes = split_scopes(case["scopeKey"], len(case["documents"]))

    assert len(set(scopes)) == 2  # 범위가 같으면 AI 가 일부러 차례로 돌린다(§8.1)
    assert case["paid"] is False  # 모든 호출이 멈추므로 모델 비용이 없다


def test_edit_during_upload_uses_two_different_scopes():
    case = next(c for c in CASES if c["group"] == "edit-during-upload")

    edit_scope, upload_scope = split_scopes(case["scopeKey"], len(case["documents"]))

    assert edit_scope != upload_scope  # 같은 범위는 Spring 이 409 로 미리 거절한다
    assert case["edit"]["wikiTitle"]


def test_case_documents_exist():
    for case in CASES:
        paths = expand_documents(case["documents"], root=AI_ROOT)
        assert paths or case["group"] == "edit", case["id"]
        if case["group"] == "edit":
            assert case["edit"]["wikiTitle"] and case["edit"]["instruction"]


def _api_with(handler):
    import httpx
    api = _run.Api("https://x", "a@b", "pw")
    api.client = httpx.Client(base_url="https://x", transport=httpx.MockTransport(handler))
    return api


def test_CSRF_쿠키가_만료돼_403_이면_다시_로그인하고_한_번_더_보낸다():
    # 백엔드 CSRF 쿠키는 2시간 뒤 만료된다(CsrfTokenService.CSRF_MAX_AGE). 만료되면 401 이 아니라 403 이다.
    import httpx
    calls = []

    def handler(request):
        calls.append((request.method, request.url.path))
        if request.url.path == "/api/v1/auth/csrf":
            return httpx.Response(200, headers={"set-cookie": "XSRF-TOKEN=t2; Path=/"})
        if request.url.path == "/api/v1/auth/login":
            return httpx.Response(200)
        if request.headers.get("X-XSRF-TOKEN") == "t2":
            return httpx.Response(200, json={"ok": True})
        return httpx.Response(403, json={"code": "CSRF_TOKEN_INVALID"})

    response = _api_with(handler).request("POST", "/api/v1/questions", json={})
    assert response.status_code == 200
    assert calls == [("POST", "/api/v1/questions"), ("GET", "/api/v1/auth/csrf"),
                     ("POST", "/api/v1/auth/login"), ("POST", "/api/v1/questions")]


def test_CSRF_가_아닌_403_은_다시_로그인하지_않는다():
    import httpx
    calls = []

    def handler(request):
        calls.append(request.url.path)
        return httpx.Response(403, json={"code": "ACCESS_DENIED"})

    assert _api_with(handler).request("POST", "/api/v1/questions", json={}).status_code == 403
    assert calls == ["/api/v1/questions"]
