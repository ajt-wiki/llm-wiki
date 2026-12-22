"""실제 구성(Spring + PostgreSQL + AI + nginx)에서 안정성 사례 하나를 돌리고 결과를 남긴다.

설계 §8: 모든 판정은 docker compose 로 띄운 실제 구성에서 한다. 이 스크립트는 **프론트
컨테이너(nginx)의 공개 API** 만 부른다 — 로그인, 원본문서 업로드, AI 작업 시작·조회, 관리자
수정 대화(`docs/api/AJT-Backend-Public-API.postman_collection.json`). 시뮬레이터
(`backend_sim.py`, `query_gateway.py`)는 쓰지 않는다.

사례마다 멈춤 중계 서버(`hang_proxy.py`)를 사례의 규칙으로 띄웠다가 내린다. AI 컨테이너의
`ANTHROPIC_BASE_URL` 은 늘 이 중계 서버를 가리킨다(`compose.stability.yml`). 규칙이 `none`
이면 중계는 그대로 넘기기만 한다.

실행 (ai/ 에서):
    uv run python experiments/stability/run.py --case hang-all \
        --base-url https://localhost:8443 --label after \
        --out experiments/stability/results/after/hang-all.json
    uv run python experiments/stability/run.py --summarize before after

관리자 계정은 환경변수 `STABILITY_ADMIN_EMAIL`(기본 superadmin@ajt.com)과
`STABILITY_ADMIN_PASSWORD` 로 받는다. 결과 파일 형식은 README 를 본다.
"""
from __future__ import annotations

import argparse
import glob
import json
import os
import re
import socket
import statistics
import subprocess
import sys
import time
from contextlib import contextmanager
from datetime import datetime
from pathlib import Path

HERE = Path(__file__).resolve().parent
# 사례의 문서 경로는 ai/ 기준이다 — AI 테스트 이미지(/app)에도 같은 배치로 들어간다.
AI_ROOT = HERE.parents[1]
CASES_PATH = HERE / "cases.json"
RESULTS = HERE / "results"

GMS_UPSTREAM = "https://gms.ssafy.io/gmsapi/api.anthropic.com"
TERMINAL_JOB_STATUSES = {"completed", "failed", "cancelled"}
# 업로드 한 번에 20건까지(Postman 계약).
UPLOAD_BATCH = 20
# nginx 3000초(50분)보다 길게 기다려야 nginx·Spring 쪽에서 끊긴 것을 우리 쪽 시간 초과와 구분한다.
EDIT_READ_TIMEOUT_SECONDS = 3040
POLL_INTERVAL_SECONDS = 3
# 판정에서 빼는 단계: 상태를 만드는 시드, 업로드 중 수정 사례에서 겹침을 만드는 배경 업로드.
NON_VERDICT_KINDS = {"seed", "background"}


# --- 순수 함수 ---------------------------------------------------------------

def expand_documents(patterns: list[str], *, root: Path) -> list[Path]:
    """사례의 문서 목록을 실제 경로로. 글롭은 이름 순으로 펼치고, 없는 파일은 오류다."""
    paths: list[Path] = []
    for pattern in patterns:
        if glob.has_magic(pattern):
            matched = sorted(root.glob(pattern))
            if not matched:
                raise FileNotFoundError(f"맞는 파일이 없다: {pattern}")
            paths.extend(matched)
        else:
            path = root / pattern
            if not path.is_file():
                raise FileNotFoundError(f"파일이 없다: {pattern}")
            paths.append(path)
    return paths


def split_scopes(scope_key: str, count: int) -> list[str]:
    """`scopeKey` 를 문서별 범위로. 하나면 모든 문서에, 쉼표로 여럿이면 문서 순서대로 쓴다."""
    scopes = [part.strip() for part in scope_key.split(",")]
    if len(scopes) == 1:
        return scopes * count
    if len(scopes) != count:
        raise ValueError(f"범위 {len(scopes)}개와 문서 {count}건이 맞지 않는다: {scope_key!r}")
    return scopes


_USAGE_LINE = re.compile(r"deepagents usage job=(\S+)(.*)")
_USAGE_FIELDS = {"turns": "turns", "inputTokens": "input", "outputTokens": "output",
                 "cacheReadTokens": "cache_read"}


def usage_job_ids(log_text: str) -> set[str]:
    """로그에 이미 찍힌 `_log_usage` 줄의 job 값들."""
    return {m.group(1) for m in map(_USAGE_LINE.search, log_text.splitlines()) if m}


def parse_usage(log_text: str, job_ids: set[str] | None, *, edit_runs: bool = False,
                exclude: frozenset[str] = frozenset()) -> dict:
    """AI 컨테이너 로그의 `_log_usage` 줄(`deep_agents.py`)을 골라 더한다.

    업로드는 Spring 작업 ID(`job=<jobId>`)로, 관리자 수정은 작업 ID 가 없어 AI 가 붙이는
    `job=req-…` 로 고른다. 맞는 줄이 없거나 필드가 없으면 그 값은 None 이다(실패한 실행은
    `_log_usage` 를 부르지 않는다).

    `exclude` 는 사례 시작 전에 이미 로그에 있던 job 값이다. 로그 기간에 앞뒤 5초 여유를 두므로
    수정 사례를 연달아 돌리면 바로 앞 사례의 `req-…` 줄이 기간에 들어온다 — 2026-12-07
    재측정에서 앞 수정의 사용량이 더해지고, AI 를 부르지 않은 사례에 앞 사례 값이 찍혔다.
    """
    totals: dict[str, int | None] = {key: None for key in _USAGE_FIELDS}
    for line in log_text.splitlines():
        match = _USAGE_LINE.search(line)
        if not match:
            continue
        job = match.group(1)
        if job in exclude:
            continue
        wanted = (job_ids is not None and job in job_ids) or (edit_runs and job.startswith("req-"))
        if not wanted:
            continue
        fields = dict(re.findall(r"(\w+)=(\S+)", match.group(2)))
        for key, field in _USAGE_FIELDS.items():
            if field in fields:
                totals[key] = (totals[key] or 0) + int(fields[field])
    return totals


def failure_stage_of(job: dict) -> str | None:
    """AI 작업 상태(`GET /api/v1/ai-jobs/{jobId}`)에서 실패 단계를 고른다.

    문서별 `failureStage` 가 있으면 처음 것을 쓴다(`currentStage` 는 실패 지점이 아니다 —
    Postman 설명). 단계 없이 실패·중단된 작업은 `job_failed`·`job_cancelled` 다.
    """
    for document in job.get("documentResults") or []:
        if document.get("failureStage"):
            return document["failureStage"]
    status = job.get("status")
    if status == "failed":
        return "job_failed"
    if status == "cancelled":
        return "job_cancelled"
    return None


def judge_overlap(edit: dict, upload_status: str | None) -> dict:
    """업로드 중 수정 사례의 판정(설계 §2 목표, §8.1).

    통과 조건: 수정 요청이 200(반영)이고, 그 응답을 받은 순간 **다른 범위의** 업로드 작업이
    아직 `processing` 이다. 200 이어도 업로드가 이미 끝나 있었다면 수정이 업로드 뒤에 줄을 선
    것이므로 `upload_not_processing` 으로 실패다.
    """
    edit = {**edit, "uploadStatusAtEditEnd": upload_status}
    if edit["ok"] and upload_status != "processing":
        edit["ok"] = False
        edit["failureStage"] = "upload_not_processing"
    return edit


def first_call_arrivals(entries: list[dict]) -> dict[str, str]:
    """중계 기록(`hang_proxy.py` 로그)에서 범위마다 첫 모델 호출이 도착한 시각.

    범위를 알 수 없는 호출(`scope` 가 null)은 뺀다. 시각은 ISO 문자열 그대로 둔다.
    """
    arrivals: dict[str, str] = {}
    for entry in sorted(entries, key=lambda e: e["arrived_at"]):
        scope = entry.get("scope")
        if scope and scope not in arrivals:
            arrivals[scope] = entry["arrived_at"]
    return arrivals


def arrival_spread_seconds(arrivals: dict[str, str]) -> float | None:
    """범위별 첫 호출 중 가장 이른 것과 가장 늦은 것의 간격(초). 범위가 둘 미만이면 None.

    다른 범위 두 작업이 동시에 돌면 몇 초, 하나가 끝나야 다음이 시작되면 앞 작업의 길이만큼 벌어진다.
    """
    if len(arrivals) < 2:
        return None
    times = sorted(datetime.fromisoformat(value) for value in arrivals.values())
    return round((times[-1] - times[0]).total_seconds(), 1)


def pick_wiki(items: list[dict], title: str) -> dict | None:
    """수정 대상 위키: 제목이 같은 것, 없으면 제목에 `title` 이 들어간 첫 위키."""
    for item in items:
        if item.get("title") == title:
            return item
    for item in items:
        if title in (item.get("title") or ""):
            return item
    return None


def summarize(results: list[dict]) -> dict:
    """묶음별 성공·실패 수, 실패 단계별 수, 걸린 시간 중앙값."""
    summary: dict[str, dict] = {}
    for result in results:
        group = summary.setdefault(result["group"], {"ok": 0, "fail": 0, "stages": {},
                                                     "_elapsed": []})
        if result["ok"]:
            group["ok"] += 1
        else:
            group["fail"] += 1
            stage = result.get("failureStage") or "unknown"
            group["stages"][stage] = group["stages"].get(stage, 0) + 1
        if result.get("elapsedSeconds") is not None:
            group["_elapsed"].append(result["elapsedSeconds"])
    for group in summary.values():
        elapsed = group.pop("_elapsed")
        group["medianElapsedSeconds"] = statistics.median(elapsed) if elapsed else None
    return summary


def _stages_text(stages: dict) -> str:
    return ", ".join(f"{stage} {count}" for stage, count in sorted(stages.items())) or "-"


def _number(value) -> str:
    return "-" if value is None else f"{value:g}" if isinstance(value, float) else str(value)


def compare_table(summaries: dict[str, dict]) -> str:
    """라벨별 `summarize` 결과를 묶음 단위 마크다운 표 하나로."""
    labels = list(summaries)
    header = ["묶음"]
    for label in labels:
        header += [f"{label} 성공", f"{label} 실패 단계", f"{label} 시간 중앙값(초)"]
    lines = ["| " + " | ".join(header) + " |", "|" + " --- |" * len(header)]
    groups = sorted({group for summary in summaries.values() for group in summary})
    for group in groups:
        row = [group]
        for label in labels:
            stats = summaries[label].get(group)
            if stats is None:
                row += ["-", "-", "-"]
                continue
            row += [f"{stats['ok']}/{stats['ok'] + stats['fail']}",
                    _stages_text(stats["stages"]), _number(stats["medianElapsedSeconds"])]
        lines.append("| " + " | ".join(row) + " |")
    return "\n".join(lines)


def case_table(results_by_label: dict[str, list[dict]]) -> str:
    """사례 단위 표: 라벨마다 성공 여부·실패 단계·시간·턴·입력/출력/캐시 읽기 토큰."""
    labels = list(results_by_label)
    by_case = {label: {r["case"]: r for r in results} for label, results in
               results_by_label.items()}
    header = ["사례"] + [f"{label} 결과" for label in labels] \
        + [f"{label} 시간·턴·토큰(입/출/캐시)" for label in labels]
    lines = ["| " + " | ".join(header) + " |", "|" + " --- |" * len(header)]
    cases = sorted({case for results in by_case.values() for case in results})
    for case in cases:
        verdicts, numbers = [], []
        for label in labels:
            result = by_case[label].get(case)
            if result is None:
                verdicts.append("-")
                numbers.append("-")
                continue
            verdicts.append("성공" if result["ok"] else f"실패({result.get('failureStage')})")
            numbers.append(" · ".join([
                _number(result.get("elapsedSeconds")) + "s", _number(result.get("turns")),
                "/".join(_number(result.get(k)) for k in
                         ("inputTokens", "outputTokens", "cacheReadTokens"))]))
        lines.append("| " + " | ".join([case] + verdicts + numbers) + " |")
    return "\n".join(lines)


# --- 공개 API 클라이언트 -------------------------------------------------------

def _csrf_expired(response) -> bool:
    if response.status_code != 403:
        return False
    try:
        body = response.json()
    except ValueError:
        return False
    return isinstance(body, dict) and body.get("code") == "CSRF_TOKEN_INVALID"


class Api:
    """nginx 를 거쳐 Spring 공개 API 를 부른다. 인증은 쿠키(JWT)와 CSRF 이중 제출이다."""

    def __init__(self, base_url: str, email: str, password: str):
        import httpx

        self._httpx = httpx
        self.email = email
        self.password = password
        # 로컬 측정용 자체 서명 인증서라 검증하지 않는다.
        self.client = httpx.Client(base_url=base_url, verify=False,
                                   timeout=httpx.Timeout(120.0, connect=10.0))

    def login(self) -> None:
        self.client.get("/api/v1/auth/csrf").raise_for_status()
        response = self.request("POST", "/api/v1/auth/login", relogin=False,
                                json={"email": self.email, "password": self.password})
        if response.status_code != 200:
            raise SystemExit(f"로그인 실패: HTTP {response.status_code} {response.text[:200]}")

    def _csrf_header(self) -> dict:
        for cookie in self.client.cookies.jar:
            if cookie.name == "XSRF-TOKEN":
                return {"X-XSRF-TOKEN": cookie.value}
        return {}

    def request(self, method: str, path: str, *, relogin: bool = True, **kwargs):
        headers = {**kwargs.pop("headers", {}), **self._csrf_header()}
        response = self.client.request(method, path, headers=headers, **kwargs)
        if relogin and (response.status_code == 401 or _csrf_expired(response)):
            # 토큰은 1시간 뒤 만료된다(08-03 실기동 기록). 긴 시드·폴링 중이면 다시 로그인한다.
            # CSRF 쿠키는 2시간 뒤 만료되고(CsrfTokenService.CSRF_MAX_AGE), 그때는 401 이 아니라 403 이 온다.
            self.login()
            headers = {**headers, **self._csrf_header()}
            response = self.client.request(method, path, headers=headers, **kwargs)
        return response


# --- 실행 단계 ---------------------------------------------------------------

def _step(kind: str, **fields) -> dict:
    return {"kind": kind, "ok": False, "failureStage": None, "httpStatus": None,
            "elapsedSeconds": None, **fields}


def _error_stage(response) -> str:
    """HTTP 오류 응답의 단계 이름: Spring 오류 코드가 있으면 그것, 없으면 `http_<상태>`."""
    try:
        code = response.json().get("code")
    except ValueError:
        code = None
    return code or f"http_{response.status_code}"


def resolve_scope(api: Api, symbolic: str) -> dict:
    """사례의 범위 표기를 업로드 인자로. `ALL` 또는 `DEPT:<부서 이름>`(없으면 만든다)."""
    if symbolic == "ALL":
        scope = {"scopeKey": "ALL", "visibilityType": "all", "departmentIds": []}
    elif symbolic.startswith("DEPT:"):
        name = symbolic[len("DEPT:"):]
        listing = api.request("GET", "/api/v1/departments")
        listing.raise_for_status()
        department = next((d for d in listing.json()["items"] if d["name"] == name), None)
        if department is None:
            created = api.request("POST", "/api/v1/departments",
                                  json={"name": name, "managerId": None})
            created.raise_for_status()
            department = created.json()
        department_id = str(department["departmentId"])
        scope = {"scopeKey": f"D{department_id}", "visibilityType": "department",
                 "departmentIds": [department_id]}
    else:
        raise ValueError(f"알 수 없는 범위 표기: {symbolic!r}")

    # 카테고리는 그 범위 소속이어야 한다(다르면 400 — 08-03 실기동 기록).
    # 아직 위키 공간이 없는 부서 범위는 404 다 — 카테고리를 만들면 공간도 함께 생긴다(Postman).
    categories = api.request("GET", "/api/v1/document-categories",
                             params={"scopeKey": scope["scopeKey"]})
    if categories.status_code != 404:
        categories.raise_for_status()
    items = categories.json()["items"] if categories.status_code == 200 else []
    if items:
        scope["categoryId"] = str(items[0]["categoryId"])
    else:
        created = api.request("POST", "/api/v1/document-categories", json={
            "scopeKey": scope["scopeKey"], "name": "안정성 측정",
            "description": "안정성 측정용 기본 분류"})
        created.raise_for_status()
        scope["categoryId"] = str(created.json()["categoryId"])
    return scope


def start_upload(api: Api, paths: list[Path], scope: dict, kind: str = "upload") -> dict:
    """업로드하고 작업을 시작한다. 업로드만으로는 돌지 않는다(`/start` 필수)."""
    step = _step(kind, scopeKey=scope["scopeKey"], jobId=None,
                 documents=[path.name for path in paths], _started=time.monotonic())
    data = {"documentCategoryId": scope["categoryId"], "visibilityType": scope["visibilityType"]}
    if scope["departmentIds"]:
        data["departmentIds"] = scope["departmentIds"]
    files = [("files", (path.name, path.read_bytes(), "text/markdown")) for path in paths]
    uploaded = api.request("POST", "/api/v1/documents", data=data, files=files)
    step["httpStatus"] = uploaded.status_code
    if uploaded.status_code not in (201, 202):
        step["failureStage"] = _error_stage(uploaded)
        return step
    step["jobId"] = str(uploaded.json()["jobId"])
    started = api.request("POST", f"/api/v1/ai-jobs/{step['jobId']}/start")
    if started.status_code != 202:
        step["httpStatus"] = started.status_code
        step["failureStage"] = "start_" + _error_stage(started)
    return step


def wait_jobs(api: Api, steps: list[dict], *, deadline: float) -> None:
    """시작된 업로드 작업들이 끝날 때까지 돌아가며 조회한다."""
    import httpx

    pending = [s for s in steps if s["jobId"] and s["failureStage"] is None]
    while pending and time.monotonic() < deadline:
        for step in list(pending):
            try:
                response = api.request("GET", f"/api/v1/ai-jobs/{step['jobId']}")
            except httpx.HTTPError:
                continue  # 일시적 연결 오류는 다음 조회에서 다시 본다
            if response.status_code != 200:
                continue
            job = response.json()
            step["status"] = job.get("status")
            if job.get("status") in TERMINAL_JOB_STATUSES:
                step["elapsedSeconds"] = round(time.monotonic() - step["_started"], 1)
                step["failureStage"] = failure_stage_of(job)
                step["ok"] = job["status"] == "completed" and step["failureStage"] is None
                pending.remove(step)
        if pending:
            time.sleep(POLL_INTERVAL_SECONDS)
    for step in pending:
        step["failureStage"] = "poll_timeout"
        step["elapsedSeconds"] = round(time.monotonic() - step["_started"], 1)


def job_status(api: Api, step: dict) -> str | None:
    """업로드 작업의 지금 상태. 조회하지 못하면 None 이다."""
    import httpx

    if not step["jobId"]:
        return None
    try:
        response = api.request("GET", f"/api/v1/ai-jobs/{step['jobId']}")
    except httpx.HTTPError:
        return None  # 일시적 연결 오류 — wait_jobs 와 같게 다룬다
    return response.json().get("status") if response.status_code == 200 else None


def wait_processing(api: Api, step: dict, *, limit_seconds: float = 120) -> None:
    """업로드 작업이 실제로 변환 중(`processing`)이 될 때까지 기다린다(업로드 중 수정 사례)."""
    end = time.monotonic() + limit_seconds
    while step["jobId"] and time.monotonic() < end:
        status = job_status(api, step)
        if status is not None and status != "waiting":
            return
        time.sleep(1)


def find_wiki(api: Api, scope_key: str, title: str) -> dict | None:
    """제목으로 수정 대상 위키를 찾는다. 검색어로 먼저 찾고, 없으면 범위 전체를 훑는다."""
    found = api.request("GET", "/api/v1/wikis",
                        params={"scopeKey": scope_key, "keyword": title, "size": 20})
    if found.status_code == 200:
        wiki = pick_wiki(found.json().get("items", []), title)
        if wiki:
            return wiki
    page = 1
    while True:
        listing = api.request("GET", "/api/v1/wikis",
                              params={"scopeKey": scope_key, "page": page, "size": 20})
        if listing.status_code != 200:
            return None
        body = listing.json()
        wiki = pick_wiki(body.get("items", []), title)
        if wiki or page >= (body.get("totalPages") or 1):
            return wiki
        page += 1


def send_edit(api: Api, scope_key: str, edit: dict) -> dict:
    """관리자 수정 대화를 보낸다. 응답이 올 때까지 동기로 기다리는 경로다(nginx → Spring → AI)."""
    import httpx

    started = time.monotonic()
    step = _step("edit", scopeKey=scope_key, wikiId=None, wikiTitle=None)
    wiki = find_wiki(api, scope_key, edit["wikiTitle"])
    if wiki is None:
        step["failureStage"] = "wiki_not_found"
        return step
    step["wikiId"], step["wikiTitle"] = str(wiki["wikiId"]), wiki.get("title")
    try:
        response = api.request(
            "POST", f"/api/v1/wikis/{step['wikiId']}/chat-messages",
            json={"content": edit["instruction"]},
            timeout=httpx.Timeout(EDIT_READ_TIMEOUT_SECONDS, connect=10.0))
    except httpx.TimeoutException:
        step["failureStage"] = "client_timeout"
    else:
        step["httpStatus"] = response.status_code
        step["ok"] = response.status_code == 200
        if not step["ok"]:
            step["failureStage"] = _error_stage(response)
    step["elapsedSeconds"] = round(time.monotonic() - started, 1)
    return step


# --- 사례 실행 ---------------------------------------------------------------

def _uploads(api: Api, paths: list[Path], scopes: list[str]) -> list[dict]:
    """범위가 같은 문서는 한 작업으로, 범위가 다르면 작업을 나눠 연달아 시작한다."""
    grouped: dict[str, list[Path]] = {}
    for path, scope in zip(paths, scopes):
        grouped.setdefault(scope, []).append(path)
    return [start_upload(api, group, resolve_scope(api, scope))
            for scope, group in grouped.items()]


def _seed(api: Api, paths: list[Path], scope: dict, poll_timeout: float) -> list[dict]:
    """위키가 많은 상태를 만든다. 20건씩 한 작업으로 올리고 끝날 때까지 기다린다.

    작업 하나가 문서를 차례로 처리하므로 기다리는 시간은 문서 수만큼 늘린다.
    """
    seeds = []
    for start in range(0, len(paths), UPLOAD_BATCH):
        batch = paths[start:start + UPLOAD_BATCH]
        step = start_upload(api, batch, scope, kind="seed")
        wait_jobs(api, [step], deadline=time.monotonic() + poll_timeout * len(batch))
        seeds.append(step)
    return seeds


def run_case(case: dict, api: Api, *, poll_timeout: float, skip_seed: bool) -> list[dict]:
    """사례 하나를 실행하고 단계 목록을 돌려준다. 판정에는 `NON_VERDICT_KINDS` 가 아닌 단계만 든다.

    `edit-during-upload` 는 범위 둘을 쓴다(`scopeKey` 를 쉼표로 나눈 순서 = 문서 순서).
    1. 첫 문서를 첫 범위 Y 에 시드로 올려 수정할 위키를 만든다(판정 제외, `--skip-seed` 로 생략).
    2. 둘째 문서(큰 문서)를 둘째 범위 X 에 올려 시작한다(배경 업로드, 판정 제외).
    3. X 의 작업이 `processing` 인 동안 Y 의 위키에 관리자 수정을 보낸다.
    통과 조건은 `judge_overlap`: 수정이 200 이고 응답 순간 X 의 작업이 아직 `processing`.
    같은 범위는 Spring 이 409(`WIKI_EDIT_IN_PROGRESS`)로 미리 거절하므로 쓰지 않는다.
    `develop` 에서는 AI 의 전역 잠금 뒤에서 수정이 기다리다 nginx 60초(504) 또는
    Spring 10분 제한에 걸려 실패할 것으로 본다.
    """
    deadline = time.monotonic() + poll_timeout
    group = case["group"]
    paths = expand_documents(case["documents"], root=AI_ROOT) if case["documents"] else []

    if group == "edit":
        return [send_edit(api, case["scopeKey"], case["edit"])]

    if group == "edit-during-upload":
        edit_scope_name, upload_scope_name = split_scopes(case["scopeKey"], len(paths))
        if edit_scope_name == upload_scope_name:
            raise ValueError("edit-during-upload 는 서로 다른 두 범위가 필요하다")
        edit_scope = resolve_scope(api, edit_scope_name)
        seeds = [] if skip_seed else _seed(api, paths[:1], edit_scope, poll_timeout)
        upload = start_upload(api, paths[1:], resolve_scope(api, upload_scope_name),
                              kind="background")
        wait_processing(api, upload)
        edit = judge_overlap(send_edit(api, edit_scope["scopeKey"], case["edit"]),
                             job_status(api, upload))
        wait_jobs(api, [upload], deadline=time.monotonic() + poll_timeout)
        return seeds + [upload, edit]

    if group == "many-wikis":
        scope = resolve_scope(api, case["scopeKey"])
        seeds = [] if skip_seed else _seed(api, paths[:-1], scope, poll_timeout)
        measured = start_upload(api, paths[-1:], scope)
        wait_jobs(api, [measured], deadline=time.monotonic() + poll_timeout)
        return seeds + [measured]

    steps = _uploads(api, paths, split_scopes(case["scopeKey"], len(paths)))
    wait_jobs(api, steps, deadline=deadline)
    return steps


def to_result(case: dict, label: str, steps: list[dict], usage: dict,
              elapsed: float) -> dict:
    """단계 목록을 결과 파일 한 건으로. 여러 단계면 실패 단계 앞에 단계 종류를 붙인다."""
    measured = [s for s in steps if s["kind"] not in NON_VERDICT_KINDS]
    failed = next((s for s in measured if not s["ok"]), None)
    stage = None
    if failed is not None:
        stage = failed["failureStage"] or "unknown"
        if len(measured) > 1:
            stage = f"{failed['kind']}:{stage}"
    primary = failed or measured[0]
    clean_steps = [{k: v for k, v in s.items() if not k.startswith("_")} for s in steps]
    return {"case": case["id"], "group": case["group"], "label": label,
            "ok": failed is None, "failureStage": stage,
            "httpStatus": primary["httpStatus"],
            "elapsedSeconds": round(elapsed, 1), **usage, "steps": clean_steps}


# --- 중계 서버와 AI 로그 -------------------------------------------------------

def _port_open(port: int) -> bool:
    with socket.socket() as sock:
        sock.settimeout(0.5)
        return sock.connect_ex(("127.0.0.1", port)) == 0


@contextmanager
def hang_proxy(rule: str, *, port: int | None, upstream: str, log_path: Path):
    """사례의 멈춤 규칙으로 중계 서버를 띄웠다가 내린다. `port` 가 없으면 아무것도 안 한다."""
    if port is None:
        yield
        return
    if _port_open(port):
        raise SystemExit(f"포트 {port} 를 이미 누가 쓰고 있다 — 이전 중계 서버를 내린다")
    log_path.parent.mkdir(parents=True, exist_ok=True)
    log_path.unlink(missing_ok=True)
    process = subprocess.Popen([sys.executable, str(HERE / "hang_proxy.py"), "--port", str(port),
                                "--upstream", upstream, "--rule", rule, "--log", str(log_path)])
    try:
        for _ in range(50):
            if _port_open(port):
                break
            if process.poll() is not None:
                raise SystemExit("중계 서버가 뜨지 않았다")
            time.sleep(0.2)
        yield
    finally:
        process.terminate()
        try:
            process.wait(timeout=10)
        except subprocess.TimeoutExpired:
            process.kill()


def read_proxy_log(path: Path) -> list[dict]:
    """중계 기록(JSON 줄). 파일이 없으면(중계를 띄우지 않은 실행) 빈 목록이다."""
    if not path.is_file():
        return []
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()
            if line.strip()]


def ai_logs(project: str, since: float, until: float) -> str:
    """compose 프로젝트의 ai 컨테이너 로그(`docker compose logs ai` 와 같은 내용)를 기간으로."""
    found = subprocess.run(
        ["docker", "ps", "-q", "--filter", f"label=com.docker.compose.project={project}",
         "--filter", "label=com.docker.compose.service=ai"],
        capture_output=True, text=True, check=False)
    container = found.stdout.strip().splitlines()
    if not container:
        return ""
    # 호스트와 Docker VM 시계 차이를 감안해 앞뒤로 5초 여유를 둔다.
    logs = subprocess.run(["docker", "logs", "--since", str(int(since) - 5),
                           "--until", str(int(until) + 5), container[0]],
                          capture_output=True, text=True, check=False)
    return logs.stdout + logs.stderr


# --- 진입점 -----------------------------------------------------------------

def load_cases() -> dict[str, dict]:
    return {case["id"]: case for case in json.loads(CASES_PATH.read_text(encoding="utf-8"))}


def run_one(args) -> None:
    import warnings

    warnings.filterwarnings("ignore", message="Unverified HTTPS request")
    case = load_cases()[args.case]
    password = os.environ.get("STABILITY_ADMIN_PASSWORD")
    if not password:
        raise SystemExit("STABILITY_ADMIN_PASSWORD 가 없다 (README 의 관리자 만들기 참고)")
    api = Api(args.base_url, os.environ.get("STABILITY_ADMIN_EMAIL", "superadmin@ajt.com"),
              password)
    api.login()

    out = Path(args.out)
    proxy_port = None if args.no_proxy else args.proxy_port
    started_wall, started = time.time(), time.monotonic()
    already_logged = frozenset(usage_job_ids(ai_logs(args.compose_project, started_wall - 3600,
                                                     started_wall)))
    with hang_proxy(case["proxy"]["hang"], port=proxy_port, upstream=args.upstream,
                    log_path=out.with_suffix(".proxy.jsonl")):
        steps = run_case(case, api, poll_timeout=args.poll_timeout, skip_seed=args.skip_seed)
    elapsed = time.monotonic() - started

    measured = [s for s in steps if s["kind"] not in NON_VERDICT_KINDS]
    job_ids = {s["jobId"] for s in measured if s.get("jobId")}
    usage = parse_usage(ai_logs(args.compose_project, started_wall, time.time()),
                        job_ids, edit_runs=any(s["kind"] == "edit" for s in measured),
                        exclude=already_logged)
    result = to_result(case, args.label, steps, usage, elapsed)
    if len(set(split_scopes(case["scopeKey"], max(len(case["documents"]), 1)))) > 1:
        # 다른 범위 여러 곳에 올리는 사례: 범위마다 첫 모델 호출이 중계에 닿은 시각과 그 간격.
        result["firstCallArrivals"] = first_call_arrivals(read_proxy_log(
            out.with_suffix(".proxy.jsonl")))
        result["firstCallSpreadSeconds"] = arrival_spread_seconds(result["firstCallArrivals"])
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({k: v for k, v in result.items() if k != "steps"}, ensure_ascii=False))


def summarize_labels(labels: list[str]) -> None:
    results_by_label = {}
    for label in labels:
        files = sorted((RESULTS / label).glob("*.json"))
        results_by_label[label] = [json.loads(f.read_text(encoding="utf-8")) for f in files]
    print(compare_table({label: summarize(results)
                         for label, results in results_by_label.items()}))
    print()
    print(case_table(results_by_label))


def main() -> None:
    parser = argparse.ArgumentParser(description="실제 구성 안정성 사례 실행")
    parser.add_argument("--case", help="cases.json 의 id")
    parser.add_argument("--base-url", help="프론트 컨테이너(nginx) 주소, 예: https://localhost:8443")
    parser.add_argument("--label", choices=["before", "after", "after-pg", "after-stale", "final"])
    parser.add_argument("--out", help="결과 JSON 경로")
    parser.add_argument("--summarize", nargs="+", metavar="LABEL",
                        help="results/<라벨>/*.json 을 비교하는 표를 출력한다")
    parser.add_argument("--poll-timeout", type=float, default=3240,
                        help="작업 완료를 기다리는 최대 초 (기본 3240 — nginx 3000초보다 길게)")
    parser.add_argument("--proxy-port", type=int, default=18080)
    parser.add_argument("--upstream", default=GMS_UPSTREAM, help="중계 서버가 넘길 모델 API")
    parser.add_argument("--no-proxy", action="store_true",
                        help="중계 서버를 띄우지 않는다 (AI 가 모델 API 를 직접 볼 때)")
    parser.add_argument("--compose-project", default="ajt-reliability")
    parser.add_argument("--skip-seed", action="store_true",
                        help="many-wikis·edit-during-upload 의 시드 업로드를 건너뛴다 (이미 넣었을 때)")
    args = parser.parse_args()

    if args.summarize:
        summarize_labels(args.summarize)
        return
    missing = [name for name in ("case", "base_url", "label", "out") if not getattr(args, name)]
    if missing:
        parser.error("필요한 인자: " + ", ".join("--" + m.replace("_", "-") for m in missing))
    run_one(args)


if __name__ == "__main__":
    main()
