"""두 요청이 같은 프로세스에서 겹쳐도 임시 색인이 섞이지 않는다 (설계 W3).

앞 판본은 `local.py` 의 연결과 루트가 모듈 전역이었다. 뒤에 연 요청이 앞 요청의 연결을
덮고, 먼저 끝난 요청의 `close` 가 남의 연결을 닫았다. 그래서 세션이 전역 잠금으로
요청을 하나씩만 받았다. 이제 연결은 요청(태스크)마다 따로다.
"""

import asyncio

from wiki_mcp.vaultfs import FederatedVaultFS, LocalVaultFS, federated


async def test_two_tasks_keep_their_own_index(tmp_path):
    async def work(name):
        await LocalVaultFS.open(tmp_path / name, name, job_id="j")
        await asyncio.sleep(0.05)          # 다른 작업이 open 할 틈
        fs = LocalVaultFS(name, "j")
        row = await fs.resolve_scope(name)
        await LocalVaultFS.close()
        return row["scope_key"]

    assert await asyncio.gather(work("A"), work("B")) == ["A", "B"]


async def test_closing_one_task_does_not_close_the_other(tmp_path):
    b_opened = asyncio.Event()
    a_closed = asyncio.Event()

    async def first():
        await LocalVaultFS.open(tmp_path / "A", "A", job_id="j")
        await b_opened.wait()
        await LocalVaultFS.close()
        a_closed.set()

    async def second():
        await LocalVaultFS.open(tmp_path / "B", "B", job_id="j")
        b_opened.set()
        await a_closed.wait()
        try:
            row = await LocalVaultFS("B", "j").resolve_scope("B")
        finally:
            await LocalVaultFS.close()
        return row["scope_key"]

    _, scope_key = await asyncio.gather(first(), second())

    assert scope_key == "B"


async def test_closing_one_scope_keeps_the_other_scopes_catalog():
    """다른 범위가 아직 돌고 있다 — 그쪽 wikiId 표를 지우면 본문 지연 적재가 죽는다."""
    federated._CATALOGS["A"] = federated._Catalog()
    federated._CATALOGS["B"] = federated._Catalog()
    try:
        await FederatedVaultFS.close("A")

        assert "A" not in federated._CATALOGS
        assert "B" in federated._CATALOGS
    finally:
        await FederatedVaultFS.close()


async def test_closing_without_a_scope_clears_every_catalog():
    federated._CATALOGS["A"] = federated._Catalog()
    federated._CATALOGS["B"] = federated._Catalog()

    await FederatedVaultFS.close()

    assert federated._CATALOGS == {}
