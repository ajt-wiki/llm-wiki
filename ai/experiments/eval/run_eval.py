"""평가 세트를 실제 구성(nginx → Spring → PostgreSQL → AI)에서 돌린다.

두 단계다.

  seed  빈 스택에 원본을 올려 위키를 만들고(편집 에이전트), 부서·사원·일정을 만든다.
        만든 위키 전문을 `wiki-snapshot.json` 에, 사원·일정 정보를 `context.json` 에 남긴다.
  chat  문항마다 질문을 `trials` 번 보내고 답을 `chat.jsonl` 에 한 줄씩 남긴다.
        후속 질문은 앞 질문을 같은 대화에서 먼저 묻는다.

판정은 하지 않는다 — `grade.py` 가 결과 파일만 읽어 한다. 그래서 채점 규칙을 고쳐도 다시 돌릴
필요가 없다.

실행(저장소 `ai/` 에서):

    export STABILITY_ADMIN_PASSWORD=$(sed -n 's/^초기 비밀번호: //p' experiments/stability/.certs/admin-eval.txt)
    uv run --extra deepagents python experiments/eval/run_eval.py seed --base-url https://localhost:8444 \\
        --out experiments/eval/results/baseline
    uv run --extra deepagents python experiments/eval/run_eval.py chat --base-url https://localhost:8444 \\
        --out experiments/eval/results/baseline --trials 3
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
sys.path.insert(0, str(HERE.parent / "stability"))

import evalset  # noqa: E402
import final_checks as F  # noqa: E402
import run as R  # noqa: E402

PASSWORD = "Eval-check-1!"
KST = dt.timezone(dt.timedelta(hours=9))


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

    today = dt.datetime.now(KST).date()
    for spec in fixtures["schedules"]:
        day = today + dt.timedelta(days=spec["dayOffset"])
        body = {"title": spec["title"], "content": spec["content"], "targetText": spec["targetText"],
                "location": spec["location"], "startAt": _at(day, spec["startKst"]),
                "endAt": _at(day, spec["endKst"])}
        if spec["visibility"] == "all":
            body.update(visibilityType="all", departmentIds=[])
        else:
            scope = R.resolve_scope(api, "DEPT:" + spec["visibility"].split(":", 1)[1])
            body.update(visibilityType="department", departmentIds=scope["departmentIds"])
        created = api.request("POST", "/api/v1/schedules", json=body)
        created.raise_for_status()
        context["schedules"][spec["key"]] = {"scheduleId": str(created.json()["scheduleId"]),
                                             "date": day.isoformat(), "day": str(day.day)}

    snapshot = {key: F.wiki_contents(api, scope_key)
                for key, scope_key in context["scopes"].items()}
    (out / "wiki-snapshot.json").write_text(json.dumps(snapshot, ensure_ascii=False, indent=2),
                                            encoding="utf-8")
    (out / "context.json").write_text(json.dumps(context, ensure_ascii=False, indent=2),
                                      encoding="utf-8")
    print(f"위키 {sum(len(v) for v in snapshot.values())}개 → {out}")


def chat(base_url: str, out: Path, trials: int, ids: set[str] | None, split: str) -> None:
    data = evalset.load()
    items = data["items"]
    by_id = {i["id"]: i for i in items}
    context = json.loads((out / "context.json").read_text(encoding="utf-8"))
    askers = {key: R.Api(base_url, user["email"], PASSWORD)
              for key, user in context["users"].items()}
    for api in askers.values():
        api.login()

    chosen = [i for i in items if (ids is None or i["id"] in ids)
              and (split == "all" or evalset.split_of(i, items) == split)]
    log = out / "chat.jsonl"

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
                  "error": None if status == 200 else (body.get("code") or body.get("error")
                                                       or body.get("message"))}
        with log.open("a", encoding="utf-8") as handle:
            handle.write(json.dumps(record, ensure_ascii=False) + "\n")
        mark = "ok " if status == 200 else "ERR"
        print(f"{mark} {item['id']}#{trial} {record['seconds']}s "
              f"{(record['answer'] or record['error'] or '')[:60]!r}", flush=True)
        return record

    with R.hang_proxy("none", port=18080, upstream=R.GMS_UPSTREAM,
                      log_path=out / "chat.proxy.jsonl"):
        for trial in range(1, trials + 1):
            for item in chosen:
                if item.get("followup_of"):
                    base = dict(by_id[item["followup_of"]], id=f"{item['id']}-base",
                                asker=item.get("asker", "dev"))
                    first = ask(base, trial)
                    ask(item, trial, first.get("conversationId"))
                else:
                    ask(item, trial)


def main() -> None:
    import warnings

    warnings.filterwarnings("ignore", message="Unverified HTTPS request")
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("phase", choices=["seed", "chat"])
    parser.add_argument("--base-url", required=True)
    parser.add_argument("--out", required=True)
    parser.add_argument("--trials", type=int, default=3)
    parser.add_argument("--ids", nargs="*")
    parser.add_argument("--split", choices=["dev", "test", "all"], default="all")
    args = parser.parse_args()
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    if args.phase == "seed":
        seed(args.base_url, out)
    else:
        chat(args.base_url, out, args.trials, set(args.ids) if args.ids else None, args.split)


if __name__ == "__main__":
    main()
