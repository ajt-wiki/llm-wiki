"""한 응답에 실린 도구 호출들이 동시에 돌아도 위키 저장이 깨지지 않는다.

## 실측 (2026-12-18, 로컬 job 5, 「새 파일로 바꾸기」)

job 4 가 만든 페이지 한 장이 바뀐 원본문서를 각주 셋으로 인용하고 있었다. 재조정
지시문이 그 셋을 다 주자 모델이 같은 페이지에 `edit` 을 여러 개 한 응답에 냈고, 15초 만에

    ToolError('Error executing tool edit: UNIQUE constraint failed:
               documents.scope_id, documents.layer, documents.address')

로 잡이 죽었다. 모델 문제가 아니다. LangGraph `ToolNode` 는 한 응답의 도구 호출을
`asyncio.gather` 로 동시에 돌리고, `LocalVaultFS.write` 의 「작업 층 행이 있나 → 없으면
INSERT」 사이의 `await` 에 다른 호출이 끼어 둘 다 「없다」를 보고 INSERT 했다.

INSERT 를 upsert 로 바꾸는 것만으로는 모자라다. `edit` 은 본문을 읽고(`get`) 고쳐
쓰는(`write`) 두 단계라, 동시에 돈 두 `edit` 은 같은 옛 본문에서 출발하고 나중 것이 앞
것을 조용히 덮는다. 둘째 시험이 그 「둘 다 남는가」를 본다.

모델은 가짜다 — 돈이 들지 않는다. 그래프·도구·저장 계층은 진짜다.
"""

import asyncio

import pytest

pytest.importorskip("deepagents")

from agent_runtime.deep_agents import DeepAgentsRuntime  # noqa: E402
from agent_runtime.wiki_tools import wiki_agent_tools  # noqa: E402
from wiki_mcp.vaultfs import FederatedVaultFS  # noqa: E402

from ..mcp.test_federated_vaultfs import A101, FakeClient  # noqa: E402
from .fake_models import ScriptedModel  # noqa: E402

SCOPE, JOB = "D1-D2", "job-5"   # FakeClient 의 wikiPath 가 D1-D2 범위다

BODY = (
    "---\ntitle: 재택근무 운영 지침\ncategory: 근무\ntags: [재택근무]\n---\n\n"
    "재택근무는 주 2회까지 신청할 수 있다.\n\n"
    "신청은 전날 18시까지 팀장에게 한다.\n\n"
    "재택근무 중에는 메신저 상태를 켜 둔다.\n"
)


def _edit(old: str, new: str) -> dict:
    return {"scope": SCOPE, "path": A101, "old_text": old, "new_text": new}


@pytest.fixture
async def gateway(tmp_path):
    """백엔드 Wiki 조회 API 모드 — 실제 재조정이 도는 저장소와 같은 것."""
    client = FakeClient(bodies={"101": BODY})
    scope_id = await FederatedVaultFS.open(tmp_path, SCOPE, JOB, client=client)
    fs = FederatedVaultFS(SCOPE, JOB, client)
    # 교체 재조정은 에이전트를 돌리기 전에 인용한 위키의 본문을 당겨 둔다
    # (`get_citation_backlinks` → `_ensure_body`). job 5 도 그 상태에서 `edit` 이 왔다.
    await fs.get(scope_id, A101)
    yield fs, scope_id
    await FederatedVaultFS.close()


async def test_같은_페이지에_edit_둘이_동시에_와도_저장이_터지지_않는다(gateway):
    """job 5 그대로: 라이브 페이지에 처음 쓰는 `edit` 둘이 겹친다."""
    fs, _ = gateway
    tools = {t.name: t for t in wiki_agent_tools(fs, SCOPE)}

    results = await asyncio.gather(
        tools["edit"].call(**_edit("주 2회", "주 3회")),
        tools["edit"].call(**_edit("전날 18시", "전날 17시")),
        return_exceptions=True)

    errors = [r for r in results if isinstance(r, BaseException)]
    assert not errors, f"동시에 온 edit 이 저장 계층에서 터졌다: {errors!r}"


async def test_동시에_고친_두_곳이_모두_남는다(gateway):
    """작업 층 행이 이미 있으면 UNIQUE 는 안 걸린다 — 그래도 한쪽 수정이 사라지면 안 된다."""
    fs, scope_id = gateway
    tools = {t.name: t for t in wiki_agent_tools(fs, SCOPE)}
    await tools["edit"].call(**_edit("메신저 상태를", "메신저 접속 상태를"))

    await asyncio.gather(
        tools["edit"].call(**_edit("주 2회", "주 3회")),
        tools["edit"].call(**_edit("전날 18시", "전날 17시")))

    content = (await fs.get(scope_id, A101))["content"]
    assert "주 3회" in content, "먼저 끝난 edit 이 나중 edit 에 덮였다"
    assert "전날 17시" in content, "먼저 끝난 edit 이 나중 edit 에 덮였다"
    assert "메신저 접속 상태를" in content


async def test_한_응답의_병렬_edit_이_실행_그래프에서도_통과한다(gateway, tmp_path):
    """운영 경로(`arun` → `ToolNode`)를 그대로 태운다. 동시 실행을 정하는 것이 그래프다."""
    fs, scope_id = gateway
    model = ScriptedModel(script=[
        ("tools", [("edit", _edit("주 2회", "주 3회")),
                   ("edit", _edit("전날 18시", "전날 17시"))]),
        ("text", "끝"),
    ])
    runtime = DeepAgentsRuntime(
        model="anthropic:claude-sonnet-4-6",
        credentials={"anthropic": ("test-key", "https://gms.example/anthropic")},
        chat_model=model,
    )

    result = await runtime.arun(
        "바뀐 원본문서를 반영하라", fs=fs, scope_id=scope_id, root=tmp_path,
        scope_key=SCOPE, job_id=JOB, timeout=120)

    assert result.error is None, result.error
    content = (await fs.get(scope_id, A101))["content"]
    assert "주 3회" in content and "전날 17시" in content, content
