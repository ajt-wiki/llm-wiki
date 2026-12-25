# ai — FastAPI AI 서버

Spring이 `/internal/v1`로 부르는 내부 서버다. 소스는 `src/` 아래에 있고 패키지 설명은 `README.md`에 있다.

```
Spring ──▶ wiki_api ─┬─▶ agent_runtime ──▶ wiki_mcp   위키 편집 에이전트와 도구
                     ├─▶ document_parser              파일 → Markdown (OCR 포함)
                     └─▶ schedule_extractor           일정 문서 → 일정 초안
```

| 요청 | 시작할 파일 |
| --- | --- |
| `/wiki-transformations`, `/wiki-edits` | `src/wiki_api/session.py` |
| `/answers` | `src/wiki_api/answer_flow.py` |
| `/source-parses` | `src/wiki_api/routers/source_parse.py` |
| `/schedule-extractions` | `src/wiki_api/routers/schedule.py` |

## 경계

- DB와 서비스 파일은 Spring만 다룬다. AI 서버는 라이브 위키를 Spring 조회 API로 읽고, 작업 공간에 쓴 결과를 `lint`로 검사해 변경안으로 돌려준다.
- `wiki_api`가 가장 위, `wiki_mcp`가 가장 아래다. 아래 층은 위층을 임포트하지 않는다. `document_parser`와 `schedule_extractor`는 독립이다.
- 계약의 오류 상태는 400·401·500뿐이다. 다른 상태는 Spring이 `UNEXPECTED_STATUS`로 처리해 원인이 사라지므로 `src/wiki_api/errors.py`를 거쳐 낸다.
- `src/wiki_mcp/`는 [Lucas LLM Wiki](https://github.com/lucasastorian/llmwiki)(Apache 2.0)를 옮겨 온 코드다. 라이선스에 따라 고친 파일에 변경 사실을 남기고 `NOTICE`에 요약한다.

## 명령

Python 3.12 이상과 [uv](https://docs.astral.sh/uv/)를 쓴다.

```bash
uv sync --all-extras
cp src/.env.example src/.env                      # 처음 한 번
uv run --all-extras pytest -m "not ocr"           # ocr 시험은 로컬 Tesseract가 필요하다
INTERNAL_API_KEY=... uv run --all-extras python -m wiki_api.serve --port 8000
```

기본 런타임은 `deepagents`다. `claude-code` 런타임으로는 위키 작업과 챗봇이 돌지 않는다.

## 품질 판단과 측정

- 위키 작성과 챗봇의 품질·안정성은 Spring + PostgreSQL + AI를 함께 띄워 판단한다. Spring을 흉내 낸 서버에서는 실제에 없는 문제가 생기고 있는 문제가 가려진다.
- 답과 위키의 품질은 `experiments/eval/README.md`, 멈춤과 시간은 `experiments/stability/README.md`의 절차로 잰다. 평가의 일정 준비 단계는 제목이 같은 일정을 모두 지우므로 평가 전용 스택에서 돌린다.
- 챗봇을 고치는 동안 판정용(test) 문항은 합계만 본다. 내용을 보고 고치면 점수를 믿을 수 없다.
- 턴 수·시간·압축 기준 같은 제한값은 근거(측정이나 참고 자료)와 함께 바꾸고, 같은 사례로 전후를 비교한다.
- 비교할 측정은 모델의 정확한 ID로 돌린다. 별칭은 시점에 따라 다른 모델을 가리킨다.
- 측정 수치는 `experiments/INDEX.md`, 원인 조사는 `docs/findings/`에 적는다.
