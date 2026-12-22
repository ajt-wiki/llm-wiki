"""AI 서버와 모델 API 사이의 멈춤 중계 서버 (설계 §8 '멈춤' 묶음, W1·W2 확인용).

AI 컨테이너의 `ANTHROPIC_BASE_URL` 을 이 서버로 돌리면 모든 모델 호출이 여기를 지난다.
규칙에 걸리지 않은 호출은 `--upstream`(GMS 주소)으로 넘기고 응답을 바이트 그대로 흘려
보낸다(스트리밍 포함). 규칙에 걸린 호출은 **응답을 영영 주지 않는다** — 연결은 열어 둔 채
아무 바이트도 보내지 않으므로, AI 쪽 읽기 간격 제한·호출 상한·실행 마감이 실제로 끊는지 본다.

요청마다 `--log` 에 JSON 한 줄을 붙인다:
`{"index", "arrived_at", "finished_at", "hung", "status", "scope"}`. 멈춘 호출은 AI 쪽이 연결을
끊은 시각이 `finished_at` 이고 `status` 는 null 이다. `scope` 는 그 호출을 낸 작업의 범위
(`D3`·`ALL` 등)로, 다른 범위 두 작업의 첫 호출이 언제 왔는지 가르는 데 쓴다(`scope_of_request`).

요청 헤더(인증 키 포함)와 본문은 로그에 남기지 않는다 — 본문에서는 범위 이름만 뽑는다.

실행:
    uv run python experiments/stability/hang_proxy.py --port 18080 \
        --upstream https://gms.ssafy.io/gmsapi/api.anthropic.com \
        --rule all --log results/after/hang-all.proxy.jsonl
"""

import argparse
import asyncio
import itertools
import json
import re
from contextlib import asynccontextmanager
from datetime import datetime, timezone
from pathlib import Path

# 중계가 다시 계산하거나 연결마다 달라지는 헤더. 나머지는 그대로 넘긴다.
_HOP_BY_HOP = {
    "connection", "keep-alive", "proxy-authenticate", "proxy-authorization",
    "te", "trailers", "transfer-encoding", "upgrade", "host", "content-length",
}


def should_hang(rule: str, call_index: int) -> bool:
    """`call_index`(1부터) 번째 호출을 멈출지.

    규칙: `none`(멈추지 않음) · `all`(전부 멈춤) · `nth:<k>`(k 번째 호출만 멈춤, k ≥ 1).
    """
    if rule == "none":
        return False
    if rule == "all":
        return True
    if rule.startswith("nth:"):
        try:
            nth = int(rule[len("nth:"):])
        except ValueError:
            raise ValueError(f"알 수 없는 멈춤 규칙: {rule!r}") from None
        if nth < 1:
            raise ValueError(f"nth 는 1 이상이어야 한다: {rule!r}")
        return call_index == nth
    raise ValueError(f"알 수 없는 멈춤 규칙: {rule!r}")


# 에이전트 지시문(`agent_runtime/base.py` 의 ingest·reconcile·edit 지시)이 범위를 쓰는 모양.
_SCOPE_IN_INSTRUCTION = re.compile(r"범위 `([^`]+)`")


def scope_of_request(body: bytes) -> str | None:
    """모델 호출 본문(Messages API JSON)에서 그 호출을 낸 작업의 범위를 뽑는다.

    사용자 메시지의 지시문에 "범위 `<scopeKey>`" 문구가 들어 있다. JSON 이 아니거나 그런
    문구가 없으면 None 이다(요약 모델 호출 등).
    """
    try:
        payload = json.loads(body)
    except (ValueError, UnicodeDecodeError):
        return None
    if not isinstance(payload, dict):
        return None
    for message in payload.get("messages") or []:
        if not isinstance(message, dict) or message.get("role") != "user":
            continue
        content = message.get("content")
        texts = [content] if isinstance(content, str) else [
            block.get("text") or "" for block in content or []
            if isinstance(block, dict) and block.get("type") == "text"]
        for text in texts:
            match = _SCOPE_IN_INSTRUCTION.search(text)
            if match:
                return match.group(1)
    return None


def _now() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="milliseconds")


def build_app(*, upstream: str, rule: str, log_path: Path):
    """FastAPI 앱. 테스트하지 않는 입출력 껍데기라 판정 규칙은 `should_hang` 에만 둔다."""
    import httpx
    from fastapi import FastAPI, Request
    from fastapi.responses import Response, StreamingResponse

    should_hang(rule, 1)  # 잘못된 규칙이면 기동 전에 실패한다
    counter = itertools.count(1)
    log_path.parent.mkdir(parents=True, exist_ok=True)
    # 업스트림 응답 시간 제한은 두지 않는다 — 시간 제한은 AI 서버 쪽에서 재는 대상이다.
    client = httpx.AsyncClient(timeout=httpx.Timeout(None, connect=10.0))

    @asynccontextmanager
    async def lifespan(_app):
        yield
        await client.aclose()

    app = FastAPI(lifespan=lifespan)

    def write_log(entry: dict) -> None:
        with log_path.open("a", encoding="utf-8") as handle:
            handle.write(json.dumps(entry, ensure_ascii=False) + "\n")

    @app.api_route("/{path:path}", methods=["GET", "POST", "PUT", "PATCH", "DELETE", "HEAD"])
    async def relay(path: str, request: Request):
        entry = {"index": next(counter), "arrived_at": _now(), "finished_at": None,
                 "hung": False, "status": None, "scope": None}
        content = await request.body()
        entry["scope"] = scope_of_request(content)
        if should_hang(rule, entry["index"]):
            entry["hung"] = True
            try:
                # 아무것도 보내지 않고 상대가 끊을 때까지 기다린다.
                while not await request.is_disconnected():
                    await asyncio.sleep(0.5)
            finally:
                entry["finished_at"] = _now()
                write_log(entry)
            return Response(status_code=499)

        target = upstream.rstrip("/") + "/" + path
        if request.url.query:
            target += "?" + request.url.query
        headers = {k: v for k, v in request.headers.items() if k.lower() not in _HOP_BY_HOP}
        try:
            upstream_request = client.build_request(
                request.method, target, headers=headers, content=content)
            upstream_response = await client.send(upstream_request, stream=True)
        except httpx.HTTPError:
            entry.update(finished_at=_now(), status=502)
            write_log(entry)
            return Response(status_code=502)
        entry["status"] = upstream_response.status_code
        response_headers = {k: v for k, v in upstream_response.headers.items()
                            if k.lower() not in _HOP_BY_HOP}

        async def body():
            try:
                # aiter_raw: 압축을 풀지 않고 받은 바이트 그대로 넘긴다(content-encoding 유지).
                async for chunk in upstream_response.aiter_raw():
                    yield chunk
            finally:
                await upstream_response.aclose()
                entry["finished_at"] = _now()
                write_log(entry)

        return StreamingResponse(body(), status_code=upstream_response.status_code,
                                 headers=response_headers)

    return app


def main() -> None:
    import uvicorn

    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--host", default="0.0.0.0",
                        help="AI 컨테이너가 host.docker.internal 로 들어오므로 기본은 모든 주소")
    parser.add_argument("--upstream", required=True, help="모델 API 주소 (GMS)")
    parser.add_argument("--rule", default="none", help="none | all | nth:<k>")
    parser.add_argument("--log", type=Path, required=True, help="요청마다 JSON 한 줄")
    args = parser.parse_args()
    app = build_app(upstream=args.upstream, rule=args.rule, log_path=args.log)
    # 멈춘 요청이 종료를 붙잡지 않도록 우아한 종료는 1초만 기다린다.
    uvicorn.run(app, host=args.host, port=args.port, log_level="warning",
                timeout_graceful_shutdown=1)


if __name__ == "__main__":
    main()
