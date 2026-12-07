"""병합 전 최종 점검 — 업로드·수정 사례(run.py) 뒤에 같은 스택에서 이어 돈다.

run.py 가 다루지 않는 경로를 실제 구성(nginx → Spring → PostgreSQL → AI)에서 본다.

  1. AI 가 아닌 기능 — PostgreSQL 전환이 건드린 나머지: 가입 신청·승인·로그인, 일정 생성·조회·수정·
     삭제, 문의 등록·답변, 위키 목록·검색, 부서 범위 권한
  2. 챗봇 — 위키·일정·혼합·근거 없음·후속 질문·권한 밖 자료
  3. 원본문서 교체 — 값이 바뀐 새 판을 올리고 위키가 새 값으로 바뀌는지, 다른 문서가 바꾼 값(연차 20일)을
     되돌리지 않는지
  4. 원본문서 삭제 — 그 문서를 인용한 각주가 위키에서 사라지는지

판정은 결정적인 것만 자동으로 한다(HTTP 상태, 값이 들어 있는지, 출처의 범위). 챗봇 답변 원문은 결과
JSON 에 남겨 사람이 읽는다.

실행(저장소 `ai/` 에서):

    STABILITY_ADMIN_PASSWORD=... uv run python experiments/stability/final_checks.py \\
        --base-url https://localhost:8443 --out experiments/stability/results/final/final-checks.json
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import os
import sys
import time
import uuid
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import run as R  # noqa: E402

SOURCES = HERE.parents[0] / "corpus-ko-wiki" / "sources-realistic"
EMPLOYEE_PASSWORD = "Stability-check-1!"


class Checks:
    def __init__(self) -> None:
        self.items: list[dict] = []
        self.notes: list[dict] = []

    def note(self, name: str, **detail) -> None:
        """판정하지 않는 참고 기록."""
        self.notes.append({"name": name, **detail})
        print(f"NOTE  {name}  {json.dumps(detail, ensure_ascii=False)[:300]}")

    def add(self, name: str, ok: bool, **detail) -> bool:
        self.items.append({"name": name, "ok": bool(ok), **detail})
        print(f"{'PASS' if ok else 'FAIL'}  {name}  {json.dumps(detail, ensure_ascii=False)[:300]}")
        return bool(ok)


def _json(response) -> dict:
    try:
        return response.json()
    except ValueError:
        return {}


def _now_month() -> tuple[str, str]:
    today = dt.date.today()
    start = today.replace(day=1)
    end = (start + dt.timedelta(days=32)).replace(day=1) - dt.timedelta(days=1)
    return start.isoformat(), end.isoformat()


def wiki_contents(api: R.Api, scope_key: str = "ALL") -> dict[str, dict]:
    """범위의 위키 전부: wikiId → {title, content}."""
    out: dict[str, dict] = {}
    page = 1
    while True:
        listing = api.request("GET", "/api/v1/wikis", params={"scopeKey": scope_key,
                                                              "page": page, "size": 100})
        listing.raise_for_status()
        body = listing.json()
        for item in body["items"]:
            detail = _json(api.request("GET", f"/api/v1/wikis/{item['wikiId']}"))
            content = next((v for k, v in detail.items()
                            if "content" in k.lower() and isinstance(v, str)), "")
            out[str(item["wikiId"])] = {"title": item["title"], "content": content}
        if page >= body.get("totalPages", 1):
            return out
        page += 1


def documents(api: R.Api) -> list[dict]:
    listing = api.request("GET", "/api/v1/documents", params={"page": 1, "size": 100})
    listing.raise_for_status()
    return listing.json()["items"]


def wait_job(api: R.Api, job_id: str, limit: float = 1800) -> dict:
    end = time.monotonic() + limit
    while time.monotonic() < end:
        job = _json(api.request("GET", f"/api/v1/ai-jobs/{job_id}"))
        if job.get("status") in R.TERMINAL_JOB_STATUSES:
            return job
        time.sleep(R.POLL_INTERVAL_SECONDS)
    return {"status": "poll_timeout"}


# --- 1. AI 가 아닌 기능 ---------------------------------------------------------

def non_ai(api: R.Api, base_url: str, checks: Checks) -> dict:
    departments = api.request("GET", "/api/v1/departments")
    checks.add("부서 목록", departments.status_code == 200, http=departments.status_code)
    dept = R.resolve_scope(api, "DEPT:안정성측정Q")      # 사원 소속 부서 — D 범위 위키와 무관
    dept_id = dept["departmentIds"][0]

    email = f"stability-{uuid.uuid4().hex[:8]}@ajt.com"
    anon = R.Api(base_url, email, EMPLOYEE_PASSWORD)
    anon.client.get("/api/v1/auth/csrf")
    signup = anon.request("POST", "/api/v1/auth/signup", relogin=False, json={
        "email": email, "password": EMPLOYEE_PASSWORD, "name": "점검사원", "departmentId": dept_id})
    checks.add("회원가입 신청", signup.status_code in (200, 201, 202), http=signup.status_code,
               body=signup.text[:200] if signup.status_code >= 300 else None)
    user_id = _json(signup).get("userId")
    approve = api.request("POST", f"/api/v1/signup-requests/{user_id}/approve")
    checks.add("가입 승인", approve.status_code in (200, 204), http=approve.status_code)
    employee = R.Api(base_url, email, EMPLOYEE_PASSWORD)
    try:
        employee.login()
        checks.add("승인된 사원 로그인", True)
    except SystemExit as exc:
        checks.add("승인된 사원 로그인", False, error=str(exc))

    start, end = _now_month()
    starts_at = f"{dt.date.today().isoformat()}T01:00:00Z"
    ends_at = f"{dt.date.today().isoformat()}T03:00:00Z"
    created = api.request("POST", "/api/v1/schedules", json={
        "title": "전사 보안 점검의 날", "content": "전 임직원 PC 보안 점검", "targetText": "전 임직원",
        "location": "본사", "visibilityType": "all", "departmentIds": [],
        "startAt": starts_at, "endAt": ends_at})
    schedule_id = str(_json(created).get("scheduleId", ""))
    checks.add("일정 생성", created.status_code == 201 and bool(schedule_id), http=created.status_code)
    listed = employee.request("GET", "/api/v1/schedules", params={"startDate": start, "endDate": end})
    titles = [s.get("title") for s in _json(listed).get("items", [])]
    checks.add("사원이 전사 일정 조회", "전사 보안 점검의 날" in titles, http=listed.status_code)
    patched = api.request("PATCH", f"/api/v1/schedules/{schedule_id}",
                          json={"location": "본사 3층 대회의실"})
    checks.add("일정 수정", patched.status_code == 200, http=patched.status_code)
    temp = api.request("POST", "/api/v1/schedules", json={
        "title": "지울 일정", "content": "x", "targetText": "x", "location": "x",
        "visibilityType": "all", "departmentIds": [], "startAt": starts_at, "endAt": ends_at})
    deleted = api.request("DELETE", f"/api/v1/schedules/{_json(temp).get('scheduleId')}")
    checks.add("일정 삭제", deleted.status_code in (200, 204), http=deleted.status_code)

    # 문의 담당자는 승인·활성 관리자다. 빈 DB 에는 최고관리자뿐이라 후보가 없다 — 관리자를 하나 만든다.
    manager_email = f"stability-mgr-{uuid.uuid4().hex[:8]}@ajt.com"
    anon_mgr = R.Api(base_url, manager_email, EMPLOYEE_PASSWORD)
    anon_mgr.client.get("/api/v1/auth/csrf")
    mgr_signup = anon_mgr.request("POST", "/api/v1/auth/signup", relogin=False, json={
        "email": manager_email, "password": EMPLOYEE_PASSWORD, "name": "점검관리자",
        "departmentId": dept_id})
    manager_id = _json(mgr_signup).get("userId")
    api.request("POST", f"/api/v1/signup-requests/{manager_id}/approve")
    promoted = api.request("PATCH", f"/api/v1/users/{manager_id}", json={"role": "admin"})
    checks.add("사용자 역할을 관리자로 변경", promoted.status_code == 200, http=promoted.status_code,
               body=promoted.text[:200] if promoted.status_code >= 300 else None)
    assignees = _json(employee.request("GET", "/api/v1/inquiry-assignees")).get("items", [])
    assignee = next((a for a in assignees if str(a.get("assigneeId")) == str(manager_id)), None)
    checks.add("문의 담당자 후보에 관리자가 보임", assignee is not None, count=len(assignees))
    inquiry = employee.request("POST", "/api/v1/inquiries", data={
        "assigneeId": str(manager_id),
        "title": "연차 문의", "content": "연차 사용 기준이 궁금합니다.", "priority": "normal"})
    inquiry_id = _json(inquiry).get("inquiryId")
    checks.add("문의 등록(사원)", inquiry.status_code == 201, http=inquiry.status_code,
               body=inquiry.text[:200] if inquiry.status_code >= 300 else None)
    manager = R.Api(base_url, manager_email, EMPLOYEE_PASSWORD)
    manager.login()
    answered = manager.request("PUT", f"/api/v1/inquiries/{inquiry_id}/answer",
                               json={"content": "휴가 규정 위키를 참고해 주세요."})
    checks.add("문의 답변(지정된 담당 관리자)", answered.status_code in (200, 201),
               http=answered.status_code)
    detail = _json(employee.request("GET", f"/api/v1/inquiries/{inquiry_id}"))
    checks.add("사원이 답변 확인", bool(detail.get("answer")))

    found = _json(employee.request("GET", "/api/v1/wikis", params={"keyword": "휴가"}))
    checks.add("위키 제목 검색(사원, '휴가')", found.get("totalCount", 0) > 0,
               total=found.get("totalCount"))
    body = _json(employee.request("GET", "/api/v1/wikis", params={"keyword": "연차"}))
    checks.note("알려진 한계 — 공개 위키 검색은 제목만 본다(WikiQueryService 주석, 계약은 제목+본문)",
                bodyKeyword="연차", total=body.get("totalCount"))
    big_scope = R.resolve_scope(api, "DEPT:안정성측정D")["scopeKey"]
    leaked = _json(employee.request("GET", "/api/v1/wikis", params={"scopeKey": big_scope}))
    leaked_items = leaked.get("items", []) if isinstance(leaked, dict) else []
    checks.add("사원은 다른 부서 위키를 볼 수 없다", not leaked_items, scope=big_scope,
               seen=len(leaked_items))
    return {"employee": employee, "bigScope": big_scope, "scheduleTitle": "전사 보안 점검의 날"}


# --- 2. 챗봇 -----------------------------------------------------------------

def chatbot(api: R.Api, ctx: dict, checks: Checks) -> list[dict]:
    employee: R.Api = ctx["employee"]
    big_wiki_ids = {wid for wid in wiki_contents(api, ctx["bigScope"])}
    transcripts: list[dict] = []

    def ask(question: str, conversation_id=None) -> dict:
        started = time.monotonic()
        response = employee.request("POST", "/api/v1/questions", json={
            "conversationId": conversation_id, "question": question}, timeout=300)
        body = _json(response)
        record = {"question": question, "http": response.status_code,
                  "seconds": round(time.monotonic() - started, 1),
                  "questionType": body.get("questionType"), "answer": body.get("answer"),
                  "sources": body.get("sources"), "conversationId": body.get("conversationId")}
        transcripts.append(record)
        leaked = [s for s in body.get("sources") or []
                  if s.get("type") == "wiki" and str(s.get("wikiId")) in big_wiki_ids]
        checks.add(f"챗봇 권한: 「{question[:20]}」 출처에 다른 부서 위키 없음", not leaked,
                   leaked=[s.get("wikiId") for s in leaked])
        return record

    q1 = ask("연차는 1년에 며칠 받을 수 있어?")
    checks.add("챗봇 위키: 연차 20일(개정 반영)", q1["http"] == 200 and "20" in (q1["answer"] or ""),
               type=q1["questionType"])
    q2 = ask("광역시로 출장 가면 1박 숙박비 한도가 얼마야?")
    answer2 = (q2["answer"] or "").replace(",", "")
    checks.add("챗봇 위키: 광역시 숙박비 110000원(수정 반영)", "110000" in answer2 or "11만" in answer2)
    q3 = ask("이번 달 전사 일정 알려줘")
    checks.add("챗봇 일정: 전사 보안 점검의 날", ctx["scheduleTitle"] in (q3["answer"] or "")
               and any(s.get("type") == "schedule" for s in q3["sources"] or []))
    q4 = ask("연차 규정이랑 이번 달 일정을 같이 알려줘")
    kinds = {s.get("type") for s in q4["sources"] or []}
    checks.add("챗봇 혼합: 위키·일정 출처가 함께", {"wiki", "schedule"} <= kinds, kinds=sorted(kinds))
    q5 = ask("사내 주차장 하루 이용 요금은 얼마야?")
    checks.add("챗봇 근거 없음: 숫자를 지어내지 않음(사람이 원문 확인)",
               not any(ch.isdigit() for ch in (q5["answer"] or "")), answer=(q5["answer"] or "")[:120])
    q6 = ask("그럼 반차는 몇 번 쓰면 연차 하루야?", conversation_id=q1["conversationId"])
    checks.add("챗봇 후속 질문: 반차 2회", "2" in (q6["answer"] or ""))
    return transcripts


# --- 3·4. 원본문서 교체·삭제 ----------------------------------------------------

def _document(api: R.Api, file_name: str) -> dict | None:
    # 앞선 시도가 실패했으면 failed 로 남는다 — 같은 요청을 다시 보내면 재시도된다(계약).
    matches = [d for d in documents(api) if d.get("originalFileName") == file_name
               and d.get("status") in ("completed", "failed")]
    return max(matches, key=lambda d: int(d["documentId"])) if matches else None


def replace_document(api: R.Api, checks: Checks, scratch: Path) -> None:
    doc = _document(api, "01-service-rules-v1.md")
    if not checks.add("교체할 문서(01) 찾음", doc is not None):
        return
    original = (SOURCES / "01-service-rules-v1.md").read_text(encoding="utf-8")
    changed = original.replace("09:00부터 18:00까지", "10:00부터 19:00까지")
    checks.add("교체본에 바뀐 값이 있음", changed != original)
    path = scratch / "01-service-rules-v1.md"
    path.write_text(changed, encoding="utf-8")
    response = api.request("PUT", f"/api/v1/documents/{doc['documentId']}/file",
                           files={"file": (path.name, path.read_bytes(), "text/markdown")})
    job_id = str(_json(response).get("jobId") or "")
    checks.add("문서 교체 요청", response.status_code == 202 and bool(job_id), http=response.status_code)
    if not job_id:
        return
    api.request("POST", f"/api/v1/ai-jobs/{job_id}/start")     # 이미 시작됐으면 409 — 무시
    job = wait_job(api, job_id)
    checks.add("문서 교체 작업 완료", job.get("status") == "completed",
               status=job.get("status"), stage=R.failure_stage_of(job))
    pages = wiki_contents(api)
    new_marks = ("10:00", "오전 10시", "10시부터", "19:00", "오후 7시")
    # 근무 개시·종료 문구만 본다 — 원본의 반차 표(09:00~14:00, 14:00~18:00)는 바꾸지 않았다.
    old_marks = ("09:00부터 18:00", "09:00~18:00", "09:00 ~ 18:00", "오전 9시부터 오후 6시",
                 "9시부터 18시")
    hours = [p["title"] for p in pages.values() if any(m in p["content"] for m in new_marks)]
    stale = [p["title"] for p in pages.values() if any(m in p["content"] for m in old_marks)]
    checks.add("위키가 새 근무시간(10:00~19:00)을 담음", bool(hours), pages=hours)
    checks.add("옛 근무시간(09:00~18:00)이 남지 않음", not stale, pages=stale)
    leave = [p for p in pages.values() if "연차유급휴가" in p["content"]]
    reverted = [p["title"] for p in leave if "연간 **15일**" in p["content"]
                or ("연간 15일" in p["content"] and "20일" not in p["content"])]
    checks.add("다른 문서가 바꾼 값(연차 20일)을 되돌리지 않음", not reverted, pages=reverted)


def delete_document(api: R.Api, checks: Checks) -> None:
    doc = _document(api, "06-teamlead-minutes-2024-06.md")
    if not checks.add("삭제할 문서(06) 찾음", doc is not None):
        return
    response = api.request("DELETE", f"/api/v1/documents/{doc['documentId']}")
    body = _json(response)
    checks.add("문서 삭제 요청", response.status_code == 202, http=response.status_code, body=body)
    if body.get("jobId"):
        job = wait_job(api, str(body["jobId"]))
        checks.add("걷어내기 작업 완료", job.get("status") == "completed",
                   status=job.get("status"), stage=R.failure_stage_of(job))
    still = [d for d in documents(api) if str(d["documentId"]) == str(doc["documentId"])]
    checks.add("문서 행이 지워짐", not still)
    citing = [p["title"] for p in wiki_contents(api).values()
              if "06-teamlead-minutes-2024-06.md" in p["content"]]
    checks.add("위키에 06 문서를 인용한 각주가 남지 않음", not citing, pages=citing)


def main() -> None:
    import warnings

    warnings.filterwarnings("ignore", message="Unverified HTTPS request")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", required=True)
    parser.add_argument("--out", required=True)
    parser.add_argument("--only", nargs="*", default=["non_ai", "chatbot", "replace", "delete"])
    parser.add_argument("--proxy-port", type=int, default=18080)
    args = parser.parse_args()
    api = R.Api(args.base_url, os.environ.get("STABILITY_ADMIN_EMAIL", "superadmin@ajt.com"),
                os.environ["STABILITY_ADMIN_PASSWORD"])
    api.login()
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    checks, transcripts = Checks(), []
    ctx = non_ai(api, args.base_url, checks) if "non_ai" in args.only else None
    # 측정 스택의 AI 는 모델을 호스트의 중계 서버로 부른다(compose.stability.yml). run.py 는 사례마다
    # 중계를 띄우는데 이 스크립트는 안 띄워 첫 실행에서 모델 호출이 전부 연결 실패했다 — 띄운다.
    with R.hang_proxy("none", port=args.proxy_port, upstream=R.GMS_UPSTREAM,
                      log_path=out.with_suffix(".proxy.jsonl")):
        if "chatbot" in args.only and ctx:
            transcripts = chatbot(api, ctx, checks)
        if "replace" in args.only:
            replace_document(api, checks, out.parent)
        if "delete" in args.only:
            delete_document(api, checks)
    passed = sum(c["ok"] for c in checks.items)
    out.write_text(json.dumps({"passed": passed, "total": len(checks.items),
                               "checks": checks.items, "notes": checks.notes,
                               "chatbot": transcripts},
                              ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"\n{passed}/{len(checks.items)} passed → {out}")


if __name__ == "__main__":
    main()
