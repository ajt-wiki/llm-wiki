# 평가 세트 — 위키 편집 에이전트와 챗봇의 품질

이전 측정(`../stability/`)은 **시스템이 안 죽는가**(HTTP 성공, 턴 수, 토큰)를 쟀다. 이 평가는
**결과가 맞는가**를 잰다. 원본 문서의 사실이 위키에 정확히 들어갔는지(편집 에이전트), 직원이
물으면 그 값으로 답하는지(챗봇)를 같은 정답지로 본다.

## 왜 이렇게 만들었나

| 결정 | 근거 |
| --- | --- |
| 정답의 기준을 원본 문서로 둔다 | 위키를 기준으로 삼으면 편집 에이전트의 실수가 정답이 된다. 원본 기준이면 같은 문항으로 두 에이전트를 함께 재고, 챗봇 실패를 「위키에 없음」과 「챗봇」으로 나눌 수 있다 |
| 문항마다 원문 근거 문장을 붙이고 스크립트로 확인한다 | 문항은 Claude 가 원본을 읽고 썼다. 정답은 사실 문장(`facts`)으로 적고 사실마다 근거 문장 번호를 단다. 근거 문장이 원본에 글자 그대로 있는지, 사실마다 근거가 달렸는지를 `evalset.py` 가 검사해 지어낸 정답을 막는다 |
| 사람이 문항을 검수한다(`review.md`) | 모델이 만든 평가는 모델의 문제를 물려받는다 — Shankar et al., "Who Validates the Validators?" (2024, arXiv:2404.12272). 실제로 첫 실행에서 F02 의 정답이 원문을 잘못 읽은 것이었다(아래 기록) |
| 채점은 코드로 한다 | "deterministic graders where possible, LLM graders where necessary" — Anthropic, *Demystifying evals for AI agents* (2026-01-09). 숫자는 `lint.claim_numbers` 로 표기를 맞춰 비교한다(12만 원 = 120,000원) |
| 문항 수 78, 유형을 섞는다 | 같은 글: "20-50 simple tasks drawn from real failures is a great start". 원문을 그대로 옮긴 쉬운 질문만 되지 않게 개정 충돌·회의 결정·여러 문서·원본에 없음·권한 밖·일정·후속 질문을 넣었다 |
| 같은 문항을 3번 돌리고 pass@1 과 pass^k 를 함께 본다 | 문항별 평균을 내고 같은 문항끼리 짝지어 비교한다 — Anthropic, *A statistical approach to model evaluations* (2024-11-19). pass^k(모든 시도 통과)는 고객 응대 에이전트에서 중요하다(Demystifying evals) |
| 개발용·판정용을 나눈다 | 개발용으로 고치고 판정용은 판정에만 쓴다 — Anthropic, *Writing effective tools for agents* (2025-09-11): "held-out test sets to ensure we did not overfit". 문항마다 `split`(dev/test)을 적는다 — 지금 78문항은 개발용이고 판정용은 새로 쓴다 |
| 실제 구성에서만 돌린다 | nginx → Spring → PostgreSQL → AI. 가짜 서버로 잰 값은 이 프로젝트에서 판단 근거로 쓰지 않는다 |

## 파일

| 파일 | 내용 |
| --- | --- |
| `dataset.json` | 문항과 실행 준비물(올릴 원본, 사원, 일정) |
| `sources/dev-oncall.md` | 권한 시험용 부서 전용 문서(개발팀만 볼 수 있다) |
| `evalset.py` | 세트 검사와 공용 판정 함수 |
| `run_eval.py` | `seed`(원본 업로드·사원·일정) → `chat`(문항마다 질문) |
| `grade.py` | 결과 폴더를 채점 — 단계 ①②③⑤⑥ 은 코드, ④답은 판정기(`judge.py`) → `graded.json` |
| `make_review.py` | 사람 검수표 `review.md` 생성 |

## 돌리는 법

스택은 `../stability/README.md` 와 같은 방식으로 띄운다(`-p ajt-eval --env-file ../stability/stack-eval.env`,
8444 포트). 최고관리자는 같은 README 의 `bootstrap-admin.sh` 로 만들고 결과를 `.certs/admin-eval.txt` 에 둔다.

```bash
cd ai
export STABILITY_ADMIN_PASSWORD=$(sed -n 's/^초기 비밀번호: //p' experiments/stability/.certs/admin-eval.txt)
uv run --extra deepagents python experiments/eval/evalset.py                       # 세트 검사
uv run --extra deepagents python experiments/eval/run_eval.py seed --base-url https://localhost:8444 --out experiments/eval/results/<이름>
uv run --extra deepagents python experiments/eval/run_eval.py chat --base-url https://localhost:8444 --out experiments/eval/results/<이름> --split dev --trials 3
uv run --extra deepagents python experiments/eval/grade.py experiments/eval/results/<이름> --judge-model claude-haiku-5-5
uv run --extra deepagents python experiments/eval/grade.py experiments/eval/results/<이름> --stages-only   # 판정기 없이 단계만
```

## 채점 규칙 (2026-12-18 바꿈)

- 답(④)은 판정기가 정답 사실마다 맞게 말함/말하지 않음/다르게 말함, 보여 준 자료에 없는 주장, 「모른다고
  안내했나」를 내고, 채점기가 정확 +1 · 모름 0 · 틀림 −1 로 정한다(`grade.answer_label`). 낱말 대조·「모른다」
  표지는 쓰지 않는다. HTTP 오류·시간 초과는 0점, 원인 「오류」.
- 단계 ①고르기 ②읽기 ③추리기 ⑤출처 ⑥권한은 단계 기록(`trace.jsonl`)·응답 출처·정답 위치(`wiki/v1/gold.json`)로
  코드가 본다. ③은 정답 절 원문(공백 정규화)이 답 단계에 보여 준 같은 페이지 본문에 있는지 본다.
- 실패 원인은 처음 끊긴 단계다. 고르기를 놓쳐도 검색으로 읽었으면 원인이 아니고, 고정 위키에 정답이 없으면 「위키」.
- 날짜 넘김·단계 기록 없음·판정 미완 기록은 점수에서 빼고 수를 따로 센다. 판정용(test) 문항은 화면에 합계만 찍는다.

## 판정용 100문항 (split test)

- 판정용 100문항(split test)을 더했다. 쓴 이는 맥락 없는 Claude 서브에이전트(작성자 W)이고, 다른 서브에이전트(검수자 R)가 2차례 검수했다. 1차 지적 20건(고침 필요 4, 권고 16)은 모두 고쳤고, 2차에서 19건 해결을 확인했으며 남은 권고 2건도 고쳤다.
- 유형별 개수: fact 47, decision 10, current_value 9, multi_doc 9, unanswerable 8, schedule 5, permission 4, dept_positive 3, mixed 3, followup 2. 처음 계획은 dept_positive 4·fact 46 이었으나, 공간 전용 문서에서 개발용 문항이 안 쓴 사실이 3개뿐이라 dept_positive 1개를 fact 로 돌렸다.
- 일정 문항 5개를 더했다. 개발용 근거와 겹치는 근거 문장은 0이다.
- 챗봇을 고치는 주 세션은 판정용 문항 내용을 읽지 않는다(개수·검사 결과만 받는다). 사람 검수는 없다.
- 기록: `test-authoring/`.

## 기록

- 2026-12-08 F02 교체. 처음 질문 「점심시간도 근무시간에 들어가?」의 정답을 「포함」으로 적었으나
  원문은 「09:00~18:00 에 중식 1시간을 포함」이다. 챗봇의 「포함되지 않아요」가 맞았고, 채점기는
  「포함되지 않」 안의 「포함」으로 통과시켰다. 고치기 전 질문으로 받은 답은 채점에서 뺀다.
- 2026-12-08 C01 에 `wiki_stale` 추가. 기준 실행의 「휴가 제도」 페이지 첫 문장이 「연간 15일의 연차를
  부여한다」로 남아 있었다(표와 아래 문단은 20일). 옛 값을 현재 규정처럼 쓴 본문 문장을 잡는다.
- 2026-12-10 챗봇을 워크플로로 바꾼 뒤 같은 날 두 이미지로 짝 비교했다 —
  `results/workflow-vs-agentloop-2026-12-10.md`. S01(「오늘 회사 일정」)은 정답이 시드한 날 기준이라 다른
  날 돌리면 틀린다 — 날짜를 실행 때 정하는 꼴(`{audit.day}` 처럼)로 고칠 것. F13·F32 는 뜻이 맞는 답을
  낱말 대조가 떨어뜨린 사례로 `review.md` 에서 사람이 판정한다.
- 2026-12-11 편집기 완전성 검사 뒤 위키를 새로 만들어 1회 쟀다 — `results/editor-coverage-2026-12-11.md`.
  C04 의 정답어 「아니」가 흐름도의 「아니오」에 걸려 기준 위키를 「있음」으로 잘못 봤다.
- 2026-12-11 채점기 수정(외부 검토 지적). ① 코드 블록(mermaid 포함)은 채점하지 않는다(`evalset.strip_code`).
  ② 부정 조각 정답어(「않」·「아니」·「안」·「없」)를 금지하고(`evalset.check`) F22·C03·C04 대안을 사실을 말하는
  꼴(「포함되지 않」·「생기지 않」 등)로 바꿨다. 회귀 테스트: `tests/experiments/test_eval_grader.py`.
  기존 결과 6개를 다시 채점했다 — 바뀐 것은 둘뿐이다: 위키 C04 가 「있음」→「흩어짐」(모든 12-08 위키 실행),
  기준 실행 C03#2 가 통과→실패(답이 「추가로 5일이 더 생기는 거 맞습니다」로 원본과 반대인데 「않」에 걸려
  통과했었다). 챗봇 pass@1: 기준 218→217/234, 12-10·12-11 실행은 그대로.
- 2026-12-11 통과 답 20개 사람 검수표 `results/coverage-1211/human-check.md` — 채점기 정밀도를 잰다(미판정).
