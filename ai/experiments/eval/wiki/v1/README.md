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

## 정답 위치(gold.json)

사실마다 그 사실이 든 위키 절을 적은 파일이다(`{문항id: {사실번호: [{wikiId, section}]}}`).

- 단위: `gold.sections` 로 자른 절.
- 표시자: 맥락 없는 Claude 서브에이전트 A·B 가 같은 후보(근거 숫자·2글자 겹침 상위 5개)와 위키 전체를 보고 따로 표시했다. 엇갈린 것만 C 가 위키를 다시 읽고 판정했다. 사람 검수는 없다.
- 개발용 72개 사실 중 A·B 일치 66, 엇갈림 6(F11#0, C01#0, D02#0, D04#0, D06#0, X01#0 — 모두 B 가 절 하나를 더 넣음). C 판정: F11·D04 는 머리말 포함, D02 는 머리말 제외(기간 시작일 빠짐), C01·X01 은 9번 페이지 FAQ 절 포함, D06 은 흐름도 절 제외(기산점 다름).
- 머리말(frontmatter) 정책: 챗봇이 머리말까지 읽으므로 다른 절과 같은 규칙으로 판정한다.
- 위키에 없는 사실 2개: D07#0(하반기 회식), D08#0(인건비 0.6%) → 빈 목록.
- 일정만 묻는 S01·S02·S03·S05 는 사실이 없어 `{}`.
- 기록: `gold-annotation/` 폴더.
- 판정용 88문항 97사실 — A·B 일치 96, 엇갈림 1(C 가 판정), 위키에 없는 사실 0. 기록: `gold-annotation/test/`.
