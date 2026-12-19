# 평가 세트 — 위키 편집 에이전트와 챗봇의 품질

이전 측정(`../stability/`)은 **시스템이 안 죽는가**(HTTP 성공, 턴 수, 토큰)를 쟀다. 이 평가는
**결과가 맞는가**를 잰다. 원본 문서의 사실이 위키에 정확히 들어갔는지(편집 에이전트), 직원이
물으면 그 값으로 답하는지(챗봇)를 같은 정답지로 본다.

## 왜 이렇게 만들었나

챗봇 부분은 2026-12-18 에 다시 설계했다 — 스펙 `docs/superpowers/specs/2026-12-18-chatbot-eval-redesign-design.md`(저장소 루트).
첫 기준값: `results/baseline-v1-20261219.md`.

| 결정 | 근거 |
| --- | --- |
| 정답의 기준을 원본 문서로 둔다 | 위키를 기준으로 삼으면 편집 에이전트의 실수가 정답이 된다. 원본 기준이면 같은 문항으로 두 에이전트를 함께 재고, 챗봇 실패를 「위키에 없음」과 「챗봇」으로 나눌 수 있다 |
| 문항마다 원문 근거 문장을 붙이고 스크립트로 확인한다 | 문항은 Claude 가 원본을 읽고 썼다. 정답은 사실 문장(`facts`)으로 적고 사실마다 근거 문장 번호를 단다. 근거 문장이 원본에 글자 그대로 있는지, 사실마다 근거가 달렸는지를 `evalset.py` 가 검사해 지어낸 정답을 막는다 |
| 평가 위키를 판 1 로 고정한다(`wiki/v1/`) | 위키가 바뀌면 점수 차이가 챗봇 때문인지 위키 때문인지 가를 수 없다. `chat` 은 시작 전에 위키 해시를 대조하고 다르면 멈춘다. 사실마다 정답 절(`wiki/v1/gold.json`)을 한 번 적어 두고 단계 판정에 쓴다 |
| 단계 ①②③⑤⑥ 은 코드로, 답 ④ 만 판정기로 본다 | "deterministic graders where possible, LLM graders where necessary" — Anthropic, *Demystifying evals for AI agents* (2026-01-09). 낱말 대조는 뜻이 맞는 답을 떨어뜨리고 틀림과 모름을 가르지 못했다(스펙 1절). 실패마다 처음 끊긴 단계를 원인으로 적어 고칠 곳을 알려 준다 |
| 점수는 정확 +1 · 모름 0 · 틀림 −1 | 요구사항 FR-QNA-004 는 근거를 못 찾으면 추측하지 말고 모른다고 하라는 것이다. 지어낸 답을 모름보다 나쁘게 센다. 틀림률은 따로 보고 채택 규칙에 쓴다 |
| 판정기는 Claude 가 단 기준 라벨로 검증한 뒤에만 쓴다 | 모델이 만든 평가는 모델의 문제를 물려받는다 — Shankar et al., "Who Validates the Validators?" (2024, arXiv:2404.12272). 검증용 100개에서 합격 기준(일치율 ≥ 95% 등)을 넘은 첫 모델(Opus 5.5)을 쓴다 — `labels/v1/README.md`. 사람 라벨은 없다 |
| 문항: 개발용 78 + 판정용 100 | 개발용으로 고치고 판정용은 판정에만 쓴다 — Anthropic, *Writing effective tools for agents* (2025-09-11): "held-out test sets to ensure we did not overfit". 판정용은 맥락 없는 서브에이전트가 썼고, 챗봇을 고치는 세션은 판정용의 합계만 본다 |
| 같은 문항을 4번 돌리고 문항 단위로 묶어 짝 비교한다 | 문항별 평균을 내고 같은 문항끼리 짝지어 비교한다 — Anthropic, *A statistical approach to model evaluations* (2024-11-19). 4회는 잡음 측정에서 한 번 더 돌려도 가를 수 있는 최소 차이가 0.01 넘게 줄지 않는 가장 작은 횟수다(`results/baseline-v1-20261219.md`) |
| 채택 규칙을 미리 정한다 | 판정용 점수 차이 95% 구간 하한 > 0 → 채택, 틀림률 차이 하한 > 0 → 기각, 그 밖 → 「가를 수 없음」(스펙 4.7). 점추정이 좋아 보여도 채택하지 않는다 |
| 실제 구성에서만 돌린다 | nginx → Spring → PostgreSQL → AI. 가짜 서버로 잰 값은 이 프로젝트에서 판단 근거로 쓰지 않는다 |

## 파일

| 파일 | 내용 |
| --- | --- |
| `dataset.json` | 문항과 실행 준비물(올릴 원본, 사원, 일정) |
| `sources/dev-oncall.md` | 권한 시험용 부서 전용 문서(개발팀만 볼 수 있다) |
| `evalset.py` | 세트 검사와 공용 판정 함수 |
| `run_eval.py` | `seed`(원본 업로드·사원·일정) · `freeze`(위키 판 얼리기) · `schedules`(실행 날 일정) · `chat`(문항마다 질문, 단계 기록 수집) |
| `grade.py` | 결과 폴더를 채점 — 단계 ①②③⑤⑥ 은 코드, ④답은 판정기(`judge.py`) → `graded.json`, `report.md` |
| `judge.py`, `judge_prompt.md` | 답 판정기(`claude -p`)와 그 지침. 지침·모델 해시가 `judge_id` 다 |
| `stats.py` | 문항 단위 신뢰구간, 잡음 분해, 가를 수 있는 최소 차이(`mde`), 채택 판정 |
| `compare.py` | 두 결과 폴더 짝 비교 → `<새폴더>/compare-<split>.md`. 판정기·문항판·위키 해시·`asOf` 가 다르면 거부한다. 채택 판정은 판정용(test)만 |
| `gold.py`, `wiki/v1/` | 평가 위키 판 1 과 사실별 정답 절(`gold.json`) |
| `calibrate.py`, `labels/v1/` | 기준 라벨과 판정기 검증. 선택 결과 `results/judge-validation.json` |
| `make_review.py` | 사람 검수표 `review.md` 생성(낱말 대조 시절의 것) |

## 돌리는 법

평가 위키 판 1 이 든 로컬 스택(`../stability/stack-slim-c.env`, 8444 포트)에서만 돌린다. 위키를 다시 만들지 않는다
(`seed` 는 새 백엔드에서 돌지 않는다). 순서: **freeze 한 번 → schedules → chat → grade → compare**.

1. **스택** — AI 컨테이너만 잴 모델로 바꿔 올린다(저장소 루트에서). 단계 기록(`AI_CHAT_TRACE=1`)은
   `compose.stability.yml` 이 켠다. 모델 덮어쓰기는 9B `compose.qwen35-9b-remote.yml`, 4B `compose.qwen35-4b.yml`.
   9B 는 먼저 메인 PC Ollama 가 답하는지 본다(`curl http://100.92.187.127:11434/api/version`).

   ```bash
   IMAGE_TAG=<AI 이미지 태그> docker compose -p <스택 프로젝트> -f docker-compose.yml \
     -f ai/experiments/stability/compose.stability.yml -f ai/experiments/eval/compose.qwen35-9b-remote.yml \
     --env-file ai/experiments/stability/stack-slim-c.env up -d --no-deps ai
   ```

2. **freeze — 한 번만.** 판 1 은 이미 얼려 있다(`wiki/v1/HASH`). 위키 판을 새로 정할 때만 다시 한다
   (`wiki/v1/README.md`). 판이 바뀌면 정답 절(`gold.json`)도 다시 적고, 이전 판의 결과와는 비교하지 않는다.
3. **schedules** — 새 결과 폴더에 앞 결과의 `context.json` 을 복사한다. 쓰는 것은 사원·공간뿐이고, 그 안의 일정 id 는
   믿지 않는다. 이 단계는 평가 일정과 제목이 같은 전체·공간 일정을 id 와 관계없이 모두 지우고(앞선 실행이 남긴 것 포함,
   다른 제목 일정은 그대로) 실행 날짜 기준으로 다시 만들어 `context.json` 의 일정·`asOf` 를 바꾼다.
   **주의: schedules 는 평가 일정과 제목이 같은 전체·공간 일정을 모두 지우므로 평가 전용 스택에서만 돌린다.**
4. **chat** — 문항마다 **4번**(반복 횟수 고정·기본값, 근거는 `results/baseline-v1-20261219.md`). 시작 전에 위키 해시를
   대조하고, 평가 제목의 일정이 `context.json` 의 일정과 정확히 같은지 본다 — 어느 쪽이든 다르면 질문을 보내기 전에
   멈춘다(일정이 다르면 schedules 를 다시 돌린다). 기록마다 물은 날(KST) `askedOn` 을 남긴다. 끝나면 AI 컨테이너
   로그에서 단계 기록을 모은다 — 컨테이너 이름이 `--ai-container` 기본값과 다르면 넘긴다.
5. **grade** — 판정기 Opus 5.5. 사용량 한도 등으로 판정이 끊기면 같은 명령을 다시 돌린다(캐시에 있는 답은 건너뛴다).
   보고서 맨 위가 「판정 미완 0」이어야 한다.
6. **compare** — 기준 폴더와 짝 비교. 채택 판정은 `--split test` 로만 낸다. `--split dev` 는 숫자만 내고 판정을
   내지 않는다(원인 분석용). 기준과 새 설정은 같은 판정기·같은 문항판·같은 위키·같은 `asOf`(날짜 맥락)·같은 반복
   횟수여야 한다 — 앞의 넷이 다르면 비교를 거부하고, 반복 횟수가 다르면 경고한다. 지금 기준값(`noise-4b-20261219-r2`·
   `noise-9b-20261219`)은 3회라, 새 변경과 비교할 때는 기준 설정도 4회로 다시 돌린다.

```bash
cd ai
export STABILITY_ADMIN_PASSWORD=<스택 최고관리자 비밀번호>   # ../stability/README.md 의 bootstrap-admin.sh 결과
OUT=experiments/eval/results/<이름>
mkdir -p $OUT && cp experiments/eval/results/noise-9b-20261219/context.json $OUT/
uv run --extra deepagents python experiments/eval/evalset.py                       # 세트 검사
uv run --extra deepagents python experiments/eval/run_eval.py schedules --base-url https://localhost:8444 --out $OUT
uv run --extra deepagents python experiments/eval/run_eval.py chat --base-url https://localhost:8444 --out $OUT --split all --trials 4
uv run --extra deepagents python experiments/eval/grade.py $OUT --stages-only   # (선택) 판정기 없이 단계만 — 기록 연결 확인
uv run --extra deepagents python experiments/eval/grade.py $OUT --judge-model claude-opus-5-5
uv run --extra deepagents python experiments/eval/compare.py experiments/eval/results/<기준> $OUT --split test
uv run --extra deepagents python experiments/eval/compare.py experiments/eval/results/<기준> $OUT --split dev
```

- `--stages-only` 도 `graded.json`·`report.md` 를 덮어쓴다. 판정기 채점 뒤에 돌리면 점수가 사라지니 그 앞에만 쓴다.
- `compare.py` 는 결과를 `<새폴더>/compare-test.md`·`compare-dev.md` 에 따로 쓴다.
- 걸리는 시간(3회 실행 시간을 4/3 배 한 추산): 9B 약 2시간 30분, 4B 약 6시간. 2시간을 넘기면 CSRF 쿠키가 만료되는데,
  실행기는 그때 다시 로그인한다(`noise-20261219.md`).

### 자정을 넘겼을 때 다시 돌리는 법

일정 문항의 정답은 `asOf`(schedules 를 돌린 날) 기준이다. chat 이 자정을 넘기면 그 뒤에 물은 일정 문항은
`stale_date` 로 표시되고 채점에서 빠져 「다시 돌릴 것」(`graded.json` 의 `rerun`, 보고서 「다시 볼 것」)에 오른다.
다시 돌리려면 schedules 를 다시 돌려야 하는데, 그러면 `asOf`·일정 id 가 바뀌어 **그 전날 받은 일정 답도 모두 맞지
않게 된다.** 그래서 채점기는 일정 문항 기록의 `askedOn` 이 지금 `context.json` 의 `asOf` 와 다르면 날짜 넘김으로 뺀다
(`askedOn` 이 없는 예전 기록은 실행기가 적은 `stale_date` 만 본다). 일정이 아닌 문항은 날짜와 무관해 다시 돌지 않는다.

1. `run_eval.py schedules --out $OUT` — 같은 폴더에서. 오늘 날짜로 일정을 다시 만든다.
2. `grade.py $OUT --stages-only` 로 `graded.json` 의 `rerun` 목록을 본다 — 이제 일정 문항 기록 전부가 오른다.
3. 그 목록의 문항 id(`#` 앞)로 `run_eval.py chat --out $OUT --split <원래 split> --ids <id…> --trials 4` — 새 기록이
   뒤에 붙고, 채점은 같은 시도의 나중 기록을 쓴다.
4. 판정기로 다시 채점한다. 「날짜 넘김 0」이 될 때까지 되풀이한다(다시 돌리다 또 자정을 넘기면 1부터).

비교하는 두 결과는 `asOf` 가 같아야 하므로, 기준 결과도 같은 날짜로 맞춘다.

## 채점 규칙 (2026-12-18 바꿈)

- 답(④)은 판정기가 정답 사실마다 맞게 말함/말하지 않음/다르게 말함, 보여 준 자료에 없는 주장, 「모른다고
  안내했나」를 내고, 채점기가 정확 +1 · 모름 0 · 틀림 −1 로 정한다(`grade.answer_label`). 낱말 대조·「모른다」
  표지는 쓰지 않는다. HTTP 오류·시간 초과는 0점, 원인 「오류」.
- 단계 ①고르기 ②읽기 ③추리기 ⑤출처 ⑥권한은 단계 기록(`trace.jsonl`)·응답 출처·정답 위치(`wiki/v1/gold.json`)로
  코드가 본다. ③은 정답 절 원문(공백 정규화)이 답 단계에 보여 준 같은 페이지 본문에 있는지 본다.
- 실패 원인은 처음 끊긴 단계다. 고르기를 놓쳐도 검색으로 읽었으면 원인이 아니고, 고정 위키에 정답이 없으면 「위키」.
- 날짜 넘김·단계 기록 없음·판정 미완 기록은 점수에서 빼고 수를 따로 센다. 판정용(test) 문항은 화면에 합계만 찍는다.
- 채택 판정은 판정용 문항에서만 낸다: 점수 차이 95% 구간 하한 > 0 → 채택, 틀림률 차이 하한 > 0 → 기각, 그 밖 →
  「가를 수 없음」. 판정 미완이 있거나 판정기가 검증을 통과하지 못했으면 판정을 내지 않는다.

## 판정 규칙의 한계

- **판정기 오차.** 판정기(Opus 5.5)는 검증용 100개에서 일치율 95%, 라벨 「틀림」을 잡는 비율 95.7%(45/47), 라벨
  「정확」을 「틀림」으로 보는 비율 2.5%(1/40)로 기준을 넘었지만 아슬아슬하다. 95% 구간(Wilson)으로 보면 일치율 하한 88.8%
  와 틀림 잡는 비율 하한 85.8% 는 기준(95%·90%) 아래이고, 정확을 틀림으로 보는 비율의 상한 12.9% 는 기준(5%) 위다. 답 100개 중 몇 개는 판정이 틀린다고 보고 읽는다. 「다시 볼 것」(숫자 경보·판정기
  「확신 없음」)은 사람이 읽어 볼 후보다.
- **기준 라벨은 Claude 가 만들었고 사람 검증은 아니다.** 라벨러와 판정기가 같은 모델(Opus 5.5)이라 같은 쪽으로 틀리는
  버릇은 일치율에 드러나지 않는다. 검증용 「틀림」은 모두 Haiku 예비 판정이 짚은 답에서 나와, Haiku 가 놓치는 종류의
  틀린 답은 적게 들어갔을 수 있다. 검증 표본은 Qwen3.5 4B·9B 의 답뿐이라 챗봇 모델을 바꾸면 검증을 다시 한다
  (`labels/v1/README.md`).
- **위키 판 1 고정.** 모든 결과는 고정 위키(해시 `256627df…`)에서만 비교된다. 편집 에이전트를 고쳐도 이 평가에는 나타나지
  않고, 위키 판을 바꾸면 정답 절을 다시 적고 기준값을 새로 낸다. 고정 위키에 정답이 없는 개발용 2문항(D07·D08)은 모른다고
  하는 것이 정답이고 원인은 「위키」로 따로 센다.
- 숫자 대조는 점수에 쓰지 않고 경보로만 쓴다. 판정기와 엇갈려도 점수는 판정기를 따른다.
- 판정용 문항으로 4회 돌려도 가를 수 있는 최소 차이는 점수 척도 약 0.096 이다. 그보다 작은 개선은 「가를 수 없음」으로
  나올 수 있다(`results/baseline-v1-20261219.md`).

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
- 2026-12-19 새 평가 첫 기준값 — `results/baseline-v1-20261219.md`. Qwen3.5 4B·9B 각 3회를 판정기 Opus 5.5 로 채점했다.
  판정용 평균 점수 4B 0.357 [0.243, 0.470], 9B 0.567 [0.461, 0.672], 짝 비교(4B → 9B) +0.210 [+0.101, +0.319] 로
  「채택」. 잡음으로 반복 횟수를 4회로 정했다. 4B 는 일정을 깨끗이 다시 만든 `noise-4b-20261219-r2` 를 쓴다 —
  `noise-4b-20261219` 는 앞 실행의 같은 제목 일정이 섞여 기준값에 쓰지 않는다(`results/noise-20261219.md`).
  이전 결과(단계 기록 없음)와는 비교하지 않는다.
