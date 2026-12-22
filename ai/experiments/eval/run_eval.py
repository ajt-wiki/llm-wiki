"""평가 세트를 실제 구성(nginx → Spring → PostgreSQL → AI)에서 돌린다.

단계는 다섯이다.

  seed  빈 스택에 원본을 올려 위키를 만들고(편집 에이전트), 부서·사원·일정을 만든다.
        만든 위키 전문을 `wiki-snapshot.json` 에, 사원·일정 정보를 `context.json` 에 남긴다.
  freeze  지금 위키를 `wiki/v1/wiki-snapshot.json` 에 얼리고 해시를 `HASH` 에 쓴다.
  schedules  평가 일정을 모두 지우고(`context.json` 의 id 와, 평가 일정과 제목이 같은 전체·공간 일정 전부)
        실행 날짜(KST) 기준으로 다시 만든다. `context.json` 의 일정·`asOf` 갱신.
  chat  문항마다 질문을 `trials` 번 보내고 답을 `chat.jsonl` 에 한 줄씩 남긴다(물은 날 `askedOn` 포함).
        후속 질문은 앞 질문을 같은 대화에서 먼저 묻는다. 시작 전에 위키 해시를 `HASH` 와 대조하고
        (다르면 멈춘다), 평가 제목의 일정이 `context.json` 의 일정과 정확히 같은지 본다(다르면 멈춘다).
        끝나면 AI 컨테이너 로그의 `CHAT_TRACE` 줄을 모아 `trace.jsonl` 에 쓴다
        (AI 서버를 `AI_CHAT_TRACE=1` 로 띄워야 한다).

판정은 하지 않는다 — `grade.py` 가 결과 파일만 읽어 한다. 그래서 채점 규칙을 고쳐도 다시 돌릴
필요가 없다.

실행(저장소 `ai/` 에서):

    export STABILITY_ADMIN_PASSWORD=$(sed -n 's/^초기 비밀번호: //p' experiments/stability/.certs/admin-eval.txt)
    uv run --extra deepagents python experiments/eval/run_eval.py seed --base-url https://localhost:8444 \\
        --out experiments/eval/results/baseline
    uv run --extra deepagents python experiments/eval/run_eval.py freeze --base-url https://localhost:8444 \\
        --context experiments/eval/results/baseline/context.json --out experiments/eval/wiki/v1
    uv run --extra deepagents python experiments/eval/run_eval.py schedules --base-url https://localhost:8444 \\
        --out experiments/eval/results/baseline
    uv run --extra deepagents python experiments/eval/run_eval.py chat --base-url https://localhost:8444 \\
        --out experiments/eval/results/baseline --split dev --trials 4
"""

from __future__ import annotations

import argparse
import datetime as dt
from datetime import date
import json
import hashlib
import os
import subprocess
import sys
import time
import uuid
from collections.abc import Iterable
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE.parent / "stability"))

import evalset  # noqa: E402
import final_checks as F  # noqa: E402
import run as R  # noqa: E402

PASSWORD = "Eval-check-1!"
KST = dt.timezone(dt.timedelta(hours=9))
WIKI_DIR = HERE / "wiki" / "v1"
TRACE_MARKER = "CHAT_TRACE "


def _admin(base_url: str) -> R.Api:
    api = R.Api(base_url, os.environ.get("STABILITY_ADMIN_EMAIL", "superadmin@ajt.com"),
                os.environ["STABILITY_ADMIN_PASSWORD"])
    api.login()
    return api


def _employee(api: R.Api, base_url: str, department_id: str, name: str) -> dict:
    email = f"eval-{uuid.uuid4().hex[:8]}@ajt.com"
    anon = R.Api(base_url, email, PASSWORD)
    anon.client.get("/api/v1/auth/csrf")
    signup = anon.request("POST", "/api/v1/auth/signup", relogin=False, json={
        "email": email, "password": PASSWORD, "name": name, "departmentId": department_id})
    signup.raise_for_status()
    user_id = signup.json()["userId"]
    api.request("POST", f"/api/v1/signup-requests/{user_id}/approve").raise_for_status()
    return {"email": email, "userId": user_id, "departmentId": department_id}


def _at(day: dt.date, hhmm: str) -> str:
    hour, minute = map(int, hhmm.split(":"))
    local = dt.datetime.combine(day, dt.time(hour, minute), tzinfo=KST)
    return local.astimezone(dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def snapshot_hash(snapshot: dict) -> str:
    """위키 스냅숏의 해시. 키 순서와 무관하다."""
    text = json.dumps(snapshot, ensure_ascii=False, sort_keys=True)
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def check_wiki(snapshot: dict, expected_hash: str) -> None:
    """평가 위키가 판 1 과 다르면 멈춘다 — 다른 위키로 잰 점수는 비교할 수 없다."""
    if snapshot_hash(snapshot) != expected_hash.strip():
        raise SystemExit("평가 위키가 판 1 과 다르다")


def schedule_body(spec: dict, day: date, scope_keys: dict[str, str]) -> dict:
    """`fixtures.schedules` 한 건을 `day`(KST) 기준 일정 생성 본문으로.

    `visibility` 는 `all` 또는 `space:<사원키>` 이고, 공간은 그 사원의 scopeKey 를 쓴다. 날짜는
    `evalset.schedule_date`(`dayOffset`, `sameWeek`).
    """
    day = evalset.schedule_date(spec, day)
    body = {"title": spec["title"], "content": spec["content"], "targetText": spec["targetText"],
            "location": spec["location"], "startAt": _at(day, spec["startKst"]),
            "endAt": _at(day, spec["endKst"])}
    if spec["visibility"] == "all":
        body.update(visibilityType="all", scopeKeys=[])
    else:
        user_key = spec["visibility"].split(":", 1)[1]
        body.update(visibilityType="space", scopeKeys=[scope_keys[user_key]])
    return body


def _space_keys(base_url: str, context: dict) -> dict[str, str]:
    """사원 키 → 그 사원의 공간 scopeKey. 그 사원으로 로그인해 `/api/v1/me` 의 `spaces` 에서 읽는다.

    부서 공간(`D<부서id>`)이 있으면 그것을, 없으면 `ALL` 이 아닌 첫 공간을 쓴다.
    """
    keys: dict[str, str] = {}
    for key, user in context["users"].items():
        api = R.Api(base_url, user["email"], PASSWORD)
        api.login()
        me = api.request("GET", "/api/v1/me")
        me.raise_for_status()
        spaces = [s["scopeKey"] for s in me.json().get("spaces", []) if s["scopeKey"] != "ALL"]
        preferred = f"D{user['departmentId']}"
        if preferred in spaces:
            keys[key] = preferred
        elif spaces:
            keys[key] = spaces[0]
    return keys


FIXTURE_VISIBILITIES = ("all", "space")   # 평가 일정의 공개 범위 — 개인 일정은 만들지 않는다
FIXTURE_WINDOW = dt.timedelta(days=365)  # 일정 목록 API 는 한 번에 최대 1년


def fixture_titles() -> set[str]:
    return {spec["title"] for spec in evalset.load()["fixtures"]["schedules"]}


def fixture_schedules(api: R.Api, around: date) -> dict[str, str]:
    """평가 일정과 제목이 같은 전체·공간 일정 — scheduleId → 제목. `around` 앞뒤 1년을 본다.

    id 가 아니라 제목으로 찾는다 — 다른 실행 폴더의 `context.json` 을 복사해 오면 그 id 는 이미 지워졌고,
    앞선 실행이 만든 같은 제목 일정이 남아 챗봇이 그것을 읽는다.
    """
    titles = fixture_titles()
    found: dict[str, str] = {}
    for start, end in ((around - FIXTURE_WINDOW, around), (around, around + FIXTURE_WINDOW)):
        listed = api.request("GET", "/api/v1/schedules",
                             params={"startDate": start.isoformat(), "endDate": end.isoformat()})
        listed.raise_for_status()
        for item in listed.json().get("items", []):
            if item.get("title") in titles and item.get("visibilityType") in FIXTURE_VISIBILITIES:
                found[str(item["scheduleId"])] = item["title"]
    return found


def check_schedules(api: R.Api, context: dict) -> None:
    """평가 제목의 일정이 `context.json` 의 일정과 정확히 같아야 한다. 다르면 멈춘다 — 남은 일정이 있으면
    챗봇이 그것을 읽고, 빠진 일정이 있으면 정답이 없다. `schedules` 단계를 다시 돌리면 맞춰진다."""
    around = date.fromisoformat(context["asOf"]) if context.get("asOf") else dt.datetime.now(KST).date()
    live = set(fixture_schedules(api, around))
    expected = {str(s["scheduleId"]) for s in (context.get("schedules") or {}).values()}
    extra, missing = sorted(live - expected), sorted(expected - live)
    if extra or missing:
        raise SystemExit(f"평가 일정이 context.json 과 다르다 — 남은 일정 {extra}, 없는 일정 {missing}. "
                         f"schedules 단계를 다시 돌릴 것")


def make_schedules(api: R.Api, base_url: str, context: dict, today: date) -> None:
    """평가 일정을 모두 지우고 `today` 기준으로 다시 만든다. 승인 대기(draft)면 승인한다.

    지우는 것은 `context.json` 에 적힌 id 와, 평가 일정과 제목이 같은 전체·공간 일정 전부다(앞선 실행이 남긴 것
    포함). 다른 제목의 일정은 건드리지 않는다.
    """
    stale = {str(old["scheduleId"]) for old in context.get("schedules", {}).values()}
    stale |= set(fixture_schedules(api, today))
    for schedule_id in sorted(stale):
        deleted = api.request("DELETE", f"/api/v1/schedules/{schedule_id}")
        if deleted.status_code != 404:   # 이미 없으면 괜찮다
            deleted.raise_for_status()
    scope_keys = _space_keys(base_url, context)
    schedules: dict = {}
    for spec in evalset.load()["fixtures"]["schedules"]:
        body = schedule_body(spec, today, scope_keys)
        created = api.request("POST", "/api/v1/schedules", json=body)
        created.raise_for_status()
        info = created.json()
        if info.get("status") == "draft":
            api.request("POST", f"/api/v1/schedules/{info['scheduleId']}/approve").raise_for_status()
        day = evalset.schedule_date(spec, today)
        schedules[spec["key"]] = {"scheduleId": str(info["scheduleId"]),
                                  "date": day.isoformat(), "day": str(day.day)}
    context["schedules"] = schedules
    context["asOf"] = today.isoformat()


def schedules_phase(base_url: str, out: Path) -> None:
    api = _admin(base_url)
    path = out / "context.json"
    context = json.loads(path.read_text(encoding="utf-8"))
    make_schedules(api, base_url, context, dt.datetime.now(KST).date())
    path.write_text(json.dumps(context, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"일정 {len(context['schedules'])}건 · asOf {context['asOf']}")


def freeze(base_url: str, context_path: Path, out: Path) -> None:
    """지금 위키를 `{기호: {wikiId: {title, content}}}` 로 얼린다. 기호는 `ALL`, `space:dev`."""
    context = json.loads(context_path.read_text(encoding="utf-8"))
    scopes = {"ALL": "ALL", "space:dev": _space_keys(base_url, context)["dev"]}
    api = _admin(base_url)
    snapshot = {symbol: F.wiki_contents(api, key) for symbol, key in scopes.items()}
    out.mkdir(parents=True, exist_ok=True)
    (out / "wiki-snapshot.json").write_text(json.dumps(snapshot, ensure_ascii=False, indent=2),
                                            encoding="utf-8")
    (out / "scopes.json").write_text(json.dumps(scopes, ensure_ascii=False, indent=2),
                                     encoding="utf-8")
    (out / "HASH").write_text(snapshot_hash(snapshot) + "\n", encoding="utf-8")
    print(f"위키 {sum(len(v) for v in snapshot.values())}개 · 해시 {snapshot_hash(snapshot)}")


def current_snapshot(api: R.Api, wiki_dir: Path) -> dict:
    scopes = json.loads((wiki_dir / "scopes.json").read_text(encoding="utf-8"))
    return {symbol: F.wiki_contents(api, key) for symbol, key in scopes.items()}


def parse_traces(lines: Iterable[str]) -> dict[str, dict]:
    """로그 줄에서 `CHAT_TRACE {json}` 만 골라 questionId → 기록. 깨진 줄은 건너뛴다."""
    traces: dict[str, dict] = {}
    for line in lines:
        _, marker, rest = line.partition(TRACE_MARKER)
        if not marker:
            continue
        try:
            trace = json.loads(rest)
        except ValueError:
            continue
        if isinstance(trace, dict) and trace.get("questionId"):
            traces[str(trace["questionId"])] = trace
    return traces


def attach_traces(records: list[dict], traces: dict[str, dict]) -> list[dict]:
    """기록마다 자기 `questionId` 의 단계 기록을 붙인다. 없으면 `missing: true`."""
    out = []
    for record in records:
        trace = traces.get(str(record.get("questionId")))
        out.append({**record, **trace} if trace else {**record, "missing": True})
    return out


def trace_rows(records: list[dict], traces: dict[str, dict]) -> list[dict]:
    """`trace.jsonl` 한 줄씩. 성공하지 못한 요청은 기록이 없는 게 당연하므로 `expected: true`."""
    rows = []
    for record in records:
        row = {"id": record["id"], "trial": record["trial"], "questionId": record.get("questionId")}
        trace = traces.get(str(record.get("questionId")))
        if trace:
            rows.append({**row, **trace})
        elif record.get("http") == 200:
            rows.append({**row, "missing": True})
        else:
            rows.append({**row, "missing": True, "expected": True})
    return rows


is_schedule_item = evalset.is_schedule_item


def date_marks(item: dict, as_of: str, today: date) -> dict:
    """기록에 붙일 날짜 표시. 물은 날(KST)은 언제나 `askedOn` 에 남긴다 — 나중에 `schedules` 를 다시 돌려 `asOf` 가
    바뀌면 채점기가 이것으로 날짜 넘김을 가른다. 일정 문항을 `asOf` 와 다른 날 물었으면 `stale_date`."""
    marks: dict = {"askedOn": today.isoformat()}
    if is_schedule_item(item) and today.isoformat() != as_of:
        marks["stale_date"] = True
    return marks


def choose_items(items: list[dict], ids: set[str] | None, split: str) -> list[dict]:
    """`--ids`·`--split` 로 문항을 고른다. split 은 문항의 `split` 필드를 쓴다."""
    return [i for i in items
            if (ids is None or i["id"] in ids) and (split == "all" or i["split"] == split)]


def progress_line(item: dict, record: dict) -> str:
    """진행 표시 한 줄. 판정용(test) 문항은 답·오류 내용을 찍지 않는다 — 챗봇을 고치는 쪽이 읽지 않게."""
    mark = "ok " if record["http"] == 200 else "ERR"
    line = f"{mark} {record['id']}#{record['trial']} {record['seconds']}s"
    if item["split"] == "test":
        return line
    return f"{line} {(record['answer'] or record['error'] or '')[:60]!r}"


def docker_log_lines(container: str, since: str) -> list[str]:
    """uvicorn 로그는 stderr 로 나가므로 stdout 과 함께 읽는다.

    `docker logs` 가 실패하면 멈춘다 — 컨테이너 이름이 틀려도 빈 로그로 넘어가면 모든 기록이 「유실」로 보인다.
    """
    done = subprocess.run(["docker", "logs", "--since", since, container],
                          capture_output=True, text=True)
    if done.returncode != 0:
        raise SystemExit(f"docker logs {container} 실패(종료 코드 {done.returncode}): "
                         f"{done.stderr.strip()}")
    return (done.stdout + "\n" + done.stderr).splitlines()


def seed(base_url: str, out: Path) -> None:
    data = evalset.load()
    fixtures = data["fixtures"]
    api = _admin(base_url)
    context: dict = {"startedAt": dt.datetime.now(KST).isoformat(), "uploads": [], "users": {},
                     "schedules": {}, "scopes": {}}

    with R.hang_proxy("none", port=18080, upstream=R.GMS_UPSTREAM,
                      log_path=out / "seed.proxy.jsonl"):
        for batch in fixtures["uploads"]:
            scope = R.resolve_scope(api, batch["scope"])
            context["scopes"][batch["scope"]] = scope["scopeKey"]
            paths = [evalset.doc_path(name) for name in batch["docs"]]
            step = R.start_upload(api, paths, scope)
            R.wait_jobs(api, [step], deadline=time.monotonic() + 3600)
            step.pop("_started", None)
            context["uploads"].append(step)
            print(f"upload {batch['scope']} {batch['docs']} → ok={step['ok']} "
                  f"stage={step['failureStage']} {step['elapsedSeconds']}s", flush=True)

    for key, spec in fixtures["users"].items():
        scope = R.resolve_scope(api, f"DEPT:{spec['department']}")
        context["scopes"][f"DEPT:{spec['department']}"] = scope["scopeKey"]
        context["users"][key] = _employee(api, base_url, scope["departmentIds"][0], spec["name"])

    make_schedules(api, base_url, context, dt.datetime.now(KST).date())

    snapshot = {key: F.wiki_contents(api, scope_key)
                for key, scope_key in context["scopes"].items()}
    (out / "wiki-snapshot.json").write_text(json.dumps(snapshot, ensure_ascii=False, indent=2),
                                            encoding="utf-8")
    (out / "context.json").write_text(json.dumps(context, ensure_ascii=False, indent=2),
                                      encoding="utf-8")
    print(f"위키 {sum(len(v) for v in snapshot.values())}개 → {out}")


def chat(base_url: str, out: Path, trials: int, ids: set[str] | None, split: str,
         ai_container: str = "ajt-slim-c-ai-1", wiki_dir: Path = WIKI_DIR) -> None:
    admin = _admin(base_url)
    check_wiki(current_snapshot(admin, wiki_dir), (wiki_dir / "HASH").read_text(encoding="utf-8"))
    context = json.loads((out / "context.json").read_text(encoding="utf-8"))
    check_schedules(admin, context)
    started_at = dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    data = evalset.load()
    items = data["items"]
    by_id = {i["id"]: i for i in items}
    askers = {key: R.Api(base_url, user["email"], PASSWORD)
              for key, user in context["users"].items()}
    for api in askers.values():
        api.login()

    chosen = choose_items(items, ids, split)
    log = out / "chat.jsonl"
    # 일정 정답은 만든 날(asOf) 기준이다. 문항을 물은 날이 다르면 정답이 달라지니 표시한다.
    as_of = context.get("asOf") or dt.datetime.now(KST).date().isoformat()
    records: list[dict] = []

    def ask(item: dict, trial: int, conversation_id=None) -> dict:
        api = askers[item.get("asker", "dev")]
        started = time.monotonic()
        try:
            response = api.request("POST", "/api/v1/questions", json={
                "conversationId": conversation_id, "question": item["question"]}, timeout=300)
            body = F._json(response)
            status = response.status_code
        except Exception as exc:  # 연결 오류도 결과로 남긴다
            body, status = {"error": repr(exc)}, None
        record = {"id": item["id"], "trial": trial, "question": item["question"],
                  "asker": item.get("asker", "dev"), "http": status,
                  "seconds": round(time.monotonic() - started, 1),
                  "answer": body.get("answer"), "sources": body.get("sources"),
                  "questionType": body.get("questionType"),
                  "conversationId": body.get("conversationId"),
                  "questionId": body.get("questionId"),
                  "error": None if status == 200 else (body.get("code") or body.get("error")
                                                       or body.get("message"))}
        record.update(date_marks(item, as_of, dt.datetime.now(KST).date()))
        records.append(record)
        with log.open("a", encoding="utf-8") as handle:
            handle.write(json.dumps(record, ensure_ascii=False) + "\n")
        print(progress_line(item, record), flush=True)
        return record

    with R.hang_proxy("none", port=18080, upstream=R.GMS_UPSTREAM,
                      log_path=out / "chat.proxy.jsonl"):
        for trial in range(1, trials + 1):
            for item in chosen:
                if item.get("followup_of"):
                    base = dict(by_id[item["followup_of"]], id=f"{item['id']}-base",
                                asker=item.get("asker", "dev"), split=item["split"])
                    first = ask(base, trial)
                    ask(item, trial, first.get("conversationId"))
                else:
                    ask(item, trial)

    traces = parse_traces(docker_log_lines(ai_container, started_at))
    rows = trace_rows(records, traces)
    with (out / "trace.jsonl").open("a", encoding="utf-8") as handle:
        for row in rows:
            handle.write(json.dumps(row, ensure_ascii=False) + "\n")
    lost = sum(1 for r in rows if r.get("missing") and not r.get("expected"))
    print(f"단계 기록 {len(rows) - sum(1 for r in rows if r.get('missing'))}줄 · "
          f"유실 {lost} · 오류 응답 {sum(1 for r in rows if r.get('expected'))}")


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    """`chat` 은 `--split` 을 꼭 적는다 — 판정용을 모르고 함께 돌리지 않게."""
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("phase", choices=["seed", "freeze", "schedules", "chat"])
    parser.add_argument("--base-url", required=True)
    parser.add_argument("--out", required=True)
    parser.add_argument("--trials", type=int, default=4)
    parser.add_argument("--ids", nargs="*")
    parser.add_argument("--ai-container", default="ajt-slim-c-ai-1")
    parser.add_argument("--context", help="freeze 가 사원·공간을 읽을 context.json")
    parser.add_argument("--split", choices=["dev", "test", "all"])
    args = parser.parse_args(argv)
    if args.phase == "chat" and not args.split:
        parser.error("chat 은 --split dev|test|all 이 필요하다")
    if args.phase == "freeze" and not args.context:
        parser.error("freeze 는 --context 가 필요하다")
    return args


def main() -> None:
    import warnings

    warnings.filterwarnings("ignore", message="Unverified HTTPS request")
    args = parse_args()
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    if args.phase == "seed":
        seed(args.base_url, out)
    elif args.phase == "freeze":
        freeze(args.base_url, Path(args.context), out)
    elif args.phase == "schedules":
        schedules_phase(args.base_url, out)
    else:
        chat(args.base_url, out, args.trials, set(args.ids) if args.ids else None, args.split,
             args.ai_container)


if __name__ == "__main__":
    main()
