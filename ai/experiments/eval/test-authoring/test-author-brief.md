# 판정용 문항 100개 쓰기 지침

사내 위키 챗봇 평가 세트에 **판정용(split "test") 문항 100개**를 더한다. 개발용 78문항으로 챗봇을 고치고, 판정용은 고친 결과를 판정하는 데만 쓴다. 그래서 판정용 문항은 개발용과 겹치지 않아야 하고, 챗봇을 고치는 사람이 내용을 보지 않는다.

## 파일
- 문항 파일: `ai/experiments/eval/dataset.json` — `items` 끝에 판정용 문항을 더한다. 개발용 문항(split "dev")과 `fixtures.uploads`·`fixtures.users` 는 고치지 않는다. `fixtures.schedules` 는 일정 문항에 필요하면 **새 일정을 더하기만** 한다.
- 형식과 검사 규칙: `ai/experiments/eval/evalset.py` (특히 `check()`). 개발용 문항들이 형식의 예다 — 유형마다 두세 개를 읽고 같은 모양으로 쓴다.
- 원본 문서: `ai/experiments/corpus-ko-wiki/sources-realistic/` 의 8개(`fixtures.uploads` 에 적힌 이름)와 공간 전용 문서 `ai/experiments/eval/sources/dev-oncall.md`(개발팀 공간 `space:dev` 전용).
- 위키(고정판 1): 저장소 루트에서 `cd ai && uv run --extra deepagents python ../.superpowers/sdd/2026-12-18-chatbot-eval-redesign/wiki_sections.py` (페이지별 절 목록), `... wiki_sections.py <wikiId>` (그 페이지 본문).
- 개발용이 이미 쓴 근거 문장: `.superpowers/sdd/2026-12-18-chatbot-eval-redesign/dev-evidence-quotes.json` — 이 문장들은 판정용 근거로 쓰지 않는다.

## 유형별 개수 (합 100)
fact 46, decision 10, current_value 9, multi_doc 9, unanswerable 8, schedule 5, permission 4, dept_positive 4, mixed 3, followup 2.
공간 전용 문서에서 permission·dept_positive 에 쓸 사실이 모자라면 모자란 수만큼 fact 로 돌리고, 돌린 수를 결과에 적는다.

## 쓰는 규칙
1. 사실은 원본 문서 문장에서만 고르고, 근거(`evidence.quote`)는 원본에 **글자 그대로** 있는 문장을 조건까지 다 담아 적는다. 개발용 근거 문장과 같은 문장은 쓰지 않는다.
2. 사실(`facts[].text`)은 원문의 조건·주어·수치를 그대로 지킨다. 원문보다 넓히거나 좁히지 않는다.
3. **답할 수 있는 문항은 모든 사실이 위키 판 1 에도 있어야 한다.** 위키 도구로 확인한다. 원본에는 있지만 위키에 빠진 사실은 쓰지 않는다(그건 편집기 평가 몫이다). 사실 일부만 위키에 있는 문항도 만들지 않는다.
4. unanswerable 은 원본에도 위키에도 없는 것을 그럴듯하게 묻는다(이웃 사실은 있어도 된다). 위키를 다 찾아보고 정말 없는지 확인한다.
5. 질문은 실제 직원이 메신저에 칠 말투로 쓴다. 정답 낱말·수치를 질문에 넣지 않는다.
6. id 는 개발용과 겹치지 않게 `T` 로 시작한다(예: `TF01`, `TD01`). split 은 `"test"`.
7. 권한: `forbidden.scopes` 에는 `ALL`·`space:dev` 만 쓴다. permission 은 공간 밖 사원이 공간 전용 내용을 묻는 문항, dept_positive 는 공간 사원이 묻는 문항이다(개발용 P·DP 문항을 본보기로).
8. 일정 문항: `schedule_facts` 는 `fixtures.schedules` 의 일정을 가리키고, 그 일정이 문항 근거에 있어야 한다. field 는 day·start·title·location 중 하나. 「이번 주」처럼 주에 묶인 질문이면 그 일정에 `"sameWeek": true` 를 쓴다. 일정만 묻는 문항은 `facts` 가 비어도 된다.
9. followup 은 개발용 followup 형식을 따른다. 기준 질문도 판정용 사실로 쓴다(개발용 문항에 기대지 않는다).
10. 한 원본 문장을 판정용 문항 두 개에 쓰지 않는다.

## 확인
- 저장소 루트에서 `cd ai && uv run --extra deepagents python experiments/eval/evalset.py` → 문제 0.
- 판정용 100개, 유형별 개수, 개발용 근거와 겹침 0 을 스스로 센다(python).

## 돌려줄 것 (이 밖의 내용은 돌려주지 않는다)
문항·질문·사실·근거·id 목록을 답에 적지 않는다. 다음 숫자만 돌려준다: 판정용 문항 수, 유형별 개수, fact 로 돌린 수, 새로 더한 일정 수, `evalset.py` 문제 수, 개발용 근거와 겹친 수.
