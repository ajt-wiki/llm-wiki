# ai — FastAPI AI 서버

Spring 이 부르는 내부 AI 서버. 공통 규칙(Git·REST 컨벤션, 요구사항, ERD)은 루트 `../docs/`, 이 서버만의
설계·측정 기록은 `docs/`(= `ai/docs/`)와 `experiments/` 에 있다.

## 일하는 방식

- **기존 코드·주석·문서는 근거이지 정답이 아니다.** 기준은 지금의 동작(코드·테스트·측정)이다. 주석이나 문서가
  동작과 다르면 그것을 고친다. 사고 이력은 주석에 쌓지 말고 `docs/findings/` 에 둔다.
- **틀린 구조는 지키지 않는다.** `ai/` 안이면 고친다. 우회 구현이나 「호환용으로 이름만 남기기」로 덮지 않는다.
- **경계 밖이 틀렸으면 변경안까지 써서 제안한다.** 바꾸는 길은 정해져 있다.
  - 계약(`../docs/api/`) — `../docs/api/README.md` 의 계약 변경 절차
  - ERD·요구사항·공통 문서 — 담당자에게 근거와 변경안을 들고 간다
  - 백엔드 코드 — AI 내부 경로(`/internal/**` 컨트롤러·`Internal*Service`·`global/ai/`)는 변경안을 보여 주고
    확인받은 뒤 고친다. 공개 API(`/api/v1/**`)·프론트·루트 파일은 담당자 MR 로 넘긴다
- 결과를 말할 때는 근거의 수준을 밝힌다 — 단위 테스트, 실제 기동 HTTP, Spring 실제 연동은 다른 수준이다.

## 지금 구조

```
Spring ──HTTP /internal/v1──▶ wiki_api ─┬─ 편집 에이전트: agent_runtime(create_agent) + wiki_mcp 도구(in-process)
                                        ├─ 챗봇: LangGraph 워크플로 (answer_flow.py)
                                        ├─ document_parser
                                        └─ schedule_extractor
```

| 엔드포인트 | 하는 일 | 시작할 파일 |
| --- | --- | --- |
| `/wiki-transformations`·`/wiki-edits` | 원본문서 → 위키 변경안. 작업층에 쓰고 lint 게이트를 거쳐 응답한다 | `src/wiki_api/session.py`, `src/agent_runtime/deep_agents.py`(`arun`), `src/wiki_mcp/tools/` |
| `/answers` | 챗봇. 목차로 고르기 → 읽기 → 답 → 모자라면 검색 1회 | `src/wiki_api/answer_flow.py` |
| `/source-parses` | 파일 → Markdown (OCR 포함) | `src/document_parser/` |
| `/schedule-extractions` | 일정 문서 → 일정 초안 | `src/schedule_extractor/` |

- AI 서버는 DB 에 접근하지 않는다. 라이브 위키는 Spring Wiki 조회 API 로 읽고, 저장·확정은 Spring 이 한다.
- 계약 응답 모양을 아는 곳은 `src/wiki_api/changes.py`(위키)와 `src/wiki_api/schemas.py` 다. 상태는 계약대로
  400·401·500 만 낸다 — 그 밖은 Spring 에서 `UNEXPECTED_STATUS` 로 뭉개진다.
- 서버에서 쓰이지 않는 경로가 아직 남아 있다 — claude-code 런타임(`claude_code.py`), `run()`·`create_deep_agent`
  경로, `complete()`·`completion.py`, `local.py` 의 백엔드 흉내 코드. 새 코드가 그것에 기대지 않게 하고, 보이면 걷어낸다.

## 명령

Python 3.12+, [uv](https://docs.astral.sh/uv/).

```bash
cd ai
uv sync --extra deepagents
cp src/.env.example src/.env                      # 최초 1회
uv run --extra deepagents pytest                  # 전체 (ocr 표시는 로컬 Tesseract 필요: -m "not ocr")
INTERNAL_API_KEY=... uv run --extra deepagents python -m wiki_api.serve --port 8000
uv run --extra deepagents python experiments/eval/evalset.py   # 평가 세트 검사
```

- 품질 평가(원본 기준 문항, 편집기·챗봇 함께): `experiments/eval/README.md`
- 실제 구성 측정(Spring + PostgreSQL + AI + nginx): `experiments/stability/README.md`
- 수치의 정본: `experiments/INDEX.md`, 측정 기록: `docs/findings/`

## 운영 규칙

- 위키 작성 능력·안정성은 **실제 구성**에서 잰다. `experiments/backend_sim.py` 로 판단하지 않는다.
- `.env*` 는 커밋하지 않는다(`src/.env.example` 만). 키·비밀번호는 출력하지 않는다.
- stage 는 경로를 하나씩 명시한다(`git add -A`·`.` 금지). 백엔드와 `ai/` 는 커밋을 나눈다.
- 브랜치·커밋·MR 전에 `../docs/conventions/git-convention.md` 를 읽는다. 원격은 GitLab(MR = PR).
- `wiki_mcp` 는 [Lucas LLM Wiki](https://github.com/lucasastorian/llmwiki)(Apache 2.0) 이식이다. 고친 파일에는
  변경 사실을 남기고 요약은 `NOTICE` 에 — 라이선스 의무다.

## 함정

- `mcp` 라는 이름의 디렉터리를 만들지 않는다 — PyPI `mcp` 를 가린다. `tests/__init__.py` 도 지우지 않는다.
- 직접 임포트하는 패키지는 전이 의존성이어도 `pyproject.toml` 에 적는다.
- 모델명은 정확히 쓴다(`claude-sonnet-4-6`). 별칭은 시점마다 다른 모델이 돼 측정 비교를 깬다.
- 파일이 없다고 판단하기 전에 다른 브랜치를 본다(`git ls-tree -r --name-only origin/develop -- ai/<경로>`).
