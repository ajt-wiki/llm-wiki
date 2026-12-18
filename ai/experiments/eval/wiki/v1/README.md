# 평가 위키 판 1

평가는 이 위키로만 잰다. 위키가 달라지면 점수를 비교할 수 없으므로, `run_eval.py chat` 은 시작 전에
지금 위키의 해시를 `HASH` 와 대조하고 다르면 멈춘다(`평가 위키가 판 1 과 다르다`).

| 파일 | 내용 |
| --- | --- |
| `wiki-snapshot.json` | `{기호: {wikiId: {title, content}}}`. 기호는 `ALL`, `space:dev` |
| `scopes.json` | 기호 → 실제 scopeKey |
| `HASH` | `snapshot_hash(snapshot)` (키 정렬 JSON 의 sha256) |

만들기(스냅숏과 해시는 `freeze` 가 쓴다):

    uv run --extra deepagents python experiments/eval/run_eval.py freeze --base-url https://localhost:8444 \
        --context experiments/eval/results/<결과폴더>/context.json --out experiments/eval/wiki/v1

DB 덤프는 저장소에 넣지 않는다. 위키를 되살릴 때 쓴다:

    mkdir -p ~/workspace/backups/ajt
    docker exec ajt-slim-c-postgres-1 pg_dump -U ajt -Fc ajt > ~/workspace/backups/ajt/eval-wiki-v1-$(date +%F).dump
