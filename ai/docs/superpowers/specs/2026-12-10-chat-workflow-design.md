# 챗봇을 에이전트 루프에서 정해진 워크플로로 바꾼다

날짜: 2026-12-10 · 브랜치 `fix/ai-agent-reliability`

## 왜

기준 측정(`experiments/eval/results/baseline/`, 78문항 × 3회, 실제 구성)에서 챗봇 실패 16회 중
5회가 **턴 상한 → 503** 이었다. 로그를 보면 모두 `search_wiki` 를 5~7번 되풀이하다 상한(8)에
걸렸다. 위키에 답이 없는 질문(U03·P01)과 편집기가 사실을 빠뜨린 질문(F33)에서 일어났다 —
"없다"고 말할 근거를 찾으려고 계속 검색한 것이다. 지침의 「없다고 말하기 전에 반드시 검색한다」가
그것을 부추겼고, 상한에 걸리면 사용자에게 장애 메시지가 나갔다.

## 참고한 기준

| 출처 | 쓰는 말 |
| --- | --- |
| Anthropic, *Building effective agents* (2024-12) | 가장 단순한 해법부터. 단계 수를 예측할 수 있으면 워크플로, 없으면 에이전트 |
| Anthropic, *Multi-agent research system* (2025-06) | 단순한 사실 확인은 도구 호출 3~10번. 에이전트가 없는 자료를 끝없이 찾는 실패 |
| OpenAI, GPT-5 prompting guide | 과다 검색을 피하라, 같은 질의를 반복하지 마라, 정해진 도구 호출 예산 |
| Google, *Sufficient Context* (arXiv 2411.06037) | 자료가 부족할 때 RAG 가 오히려 기권을 줄인다 → 충분성 판정 후 선택적 생성 |
| Azure On Your Data `inScope`, Bedrock 기본 프롬프트 | 자료에 없으면 정해진 "찾지 못함" 답 |
| LangChain RAG 문서 | 2-step RAG 는 "LLM 호출 수가 알려져 있고 상한이 있다" |
| LangGraph 문서 *Workflows and agents*, *Functional API* | 게이트·라우팅 워크플로를 `StateGraph` 로. 새 워크플로는 Graph API |

## 무엇을

챗봇만 바꾼다. 위키 편집기는 에이전트로 둔다 — 문서마다 읽을 원본·고칠 페이지·검사 후 재수정
횟수가 달라 단계 수를 정할 수 없다.

```text
START → plan    목차를 보고 열 페이지(최대 4)·일정 기간·검색어를 고른다     (모델 1)
      → fetch   코드가 페이지 본문과 일정을 가져온다
      → answer  자료로 답하고 충분성(full/partial/none)을 판정한다        (모델 2)
          ├ full                → finish
          ├ 아직 검색 안 함      → search  코드가 검색해 새 페이지(최대 3)를 읽는다
          │                         → answer (모델 3) → full/partial → finish, none → abstain
          └ 검색 뒤 partial     → finish,  none → abstain
```

- 모델 호출은 **최대 3번**. 되돌아가는 간선은 search → answer 한 번뿐이고, 검색은 상태의
  `searched` 로 한 번만 허용한다. 턴 상한이라는 실패 경로가 구조상 없다.
- `abstain` 은 정해진 문장으로 답하고 출처가 빈 200 이다 (FR-QNA-007).
- `partial` 은 모델의 답을 그대로 낸다 — 확인된 부분은 답하고 없는 부분은 없다고 말한다.
- 목차로 고를 페이지도 일정도 없으면 fetch 를 건너뛰고 바로 search 로 간다.
- 출처는 여전히 **모델의 신고 ∩ 읽은 기록**이다. 모델이 고른 페이지 번호도 목차에 있는 것만 연다.
- 모델 노드는 일시 오류(연결·429·5xx)를 LangGraph `RetryPolicy` 로 한 번 더 한다. 전체는 25초
  상한(`asyncio.wait_for`)이 감싼다.

## 바뀌는 오류

| 이전 | 이후 |
| --- | --- |
| `AGENT_TURN_LIMIT_REACHED` | 생기지 않는다 (루프가 없다) |
| `NO_WIKI_OR_SCHEDULE_WAS_READ` | 생기지 않는다 (조회는 코드가 한다) |
| 그 밖 (`AGENT_TIMED_OUT`·`MODEL_CALL_FAILED`·`ANSWER_WAS_EMPTY`) | 그대로 |

계약의 요청·응답 모양은 그대로다. 계약 설명문("에이전트가 직접 조회")과 500 대표 예시
(`NO_WIKI_OR_SCHEDULE_WAS_READ`)는 낡게 되므로 팀 합의 뒤 계약 변경 절차로 고친다.

## 어떻게 재나

`experiments/eval/` 의 같은 세트로 dev 분할을 3회 돌려 기준과 짝지어 비교하고, 고친 뒤
test 분할을 한 번 돈다. 보는 값: pass@1, pass^3, 오류 수, 실패 원인(위키에 없음/챗봇), p50·p90.
