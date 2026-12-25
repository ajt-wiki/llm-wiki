"""Browse, search, and query the reference graph. From lucas-llmwiki
`mcp/tools/search.py`.

This tool is why the wiki does not have to be injected into the prompt. The
earlier spike fed the agent the whole wiki as 300-character excerpts every step:
114k input tokens over 12 documents, and merge never fired once, because an
excerpt cannot tell you whether two pages overlap. Here the agent searches, then
reads the bodies it needs.

Changed here: addresses instead of paths, the annotation scoping arguments are
gone, and the page listing is grouped by category — the axis `wiki_category` and
the table of contents (WIKI-03) are built on.
"""

from __future__ import annotations

import logging
from contextvars import ContextVar
from typing import Literal

from mcp.server.fastmcp import Context, FastMCP

from wiki_mcp.telemetry import record_search
from wiki_mcp.vaultfs import VaultError, VaultFS

from .helpers import MATCH_ALL, MAX_LIST, MAX_SEARCH, deep_link, glob_match, label, normalize_address

logger = logging.getLogger(__name__)

_CONTEXT_CHARS = 120

# 검색이 0건일 때 다음 행동. 막다른 문구(「범위에 없다」)만 주면 에이전트가 낱말을 바꿔
# 검색을 되풀이하다 턴을 다 쓴다 — 실제 구성에서 개정 문서 한 건이 검색 40번으로 끝났다
# (점검 2026-12-07 §0 실패 2, 항목 3).
#
# 0건을 결론으로 읽게 하는 것은 develop 쪽 수정과 같다 (2026-08-06 트레이스: 조직개편 계열 7개
# 질의가 전부 0건이었고 색인은 옳았는데 에이전트가 `create` 로 가지 않았다) — 그래서 끝에
# 도구 이름을 밝힌다. 한 낱말로 한 번 더 찾게 하는 것은 검색이 낱말 단위로 바뀐 뒤의 규칙이다.
EMPTY_SEARCH_HINT = ("검색은 낱말 단위다. 한 낱말로 다시 찾는다. 두 번 찾아도 없으면 "
                     "그 내용은 위키에 없다 — `create` 로 새로 만든다.")


_SUMMARY_CHARS = 90


def _one_liner(doc: dict) -> str:
    """목록 한 줄에 붙이는 요약. 없으면 빈 문자열이다.

    **목록이 제목만 주면 에이전트가 검색으로 그것을 알아내려 한다.** 실측(2026-08-05,
    job 33): 라이브 10페이지의 제목만 받은 뒤 `search` 를 35회 불렀고 대부분 0건이었다.
    「출장 식비」가 「출장비(여비) 정산 안내」에 있다는 것을 제목만으로는 알 수 없다.

    두 출처를 같은 규칙으로 다룬다 — 조회 API 가 준 `summary`(라이브)와 본문 frontmatter 의
    `description`(작업 층에 방금 쓴 페이지). 후자는 본문이 이미 로드된 경우에만 나온다:
    목록 때문에 본문을 당기지는 않는다.
    """
    summary = (doc.get("summary") or "").strip()
    if not summary:
        content = doc.get("content") or ""
        if "description:" in content[:400]:
            from .write import extract_frontmatter_field, parse_frontmatter

            summary = (extract_frontmatter_field(parse_frontmatter(content),
                                                 "description") or "").strip()
    if not summary:
        return ""
    if len(summary) > _SUMMARY_CHARS:
        summary = summary[:_SUMMARY_CHARS].rstrip() + "…"
    return f"\n      {summary}"


# 스코프별로 이번 작업에서 이미 나온 결과집합. 반복 재질의를 알아채는 근거다.
#
# **왜 필요한가** (2026-08-06 실측): 실패한 잡에서 `search` 질의 33개가 서로 다른 결과집합
# **14개**를 냈다. 절반 이상이 같은 답의 재수신이다. 색인이 bigram OR 이라 표현을 바꿔도
# 걸리는 것이 거의 같기 때문으로, **재질의는 구조적으로 새 정보를 주지 못한다.** 그런데
# 응답에는 그 사실이 드러나지 않아 에이전트가 계속 다시 물었다.
#
# 핸들러가 아니라 **세션(태스크 컨텍스트)** 이 이력을 가진다. `SearchHandler` 는 툴 호출마다
# 새로 만들어지므로(이 파일의 `register`) 핸들러에 두면 매번 초기화된다. 그렇다고 프로세스
# 전역에 두면 서로 다른 범위의 요청이 동시에 돌 때(`wiki_api/session.py` 의 범위별 잠금) 한
# 세션의 `close` 가 다른 세션의 이력을 비우고, 같은 범위 키의 이력이 섞인다. 그래서 색인 연결
# (`vaultfs/local.py` 의 `_DB`)과 같은 규칙을 쓴다 — `LocalVaultFS.open` 이 이 세션의 빈 표를
# 넣고(`reset_search_memory`), 그 뒤 만든 툴 호출 태스크는 컨텍스트를 복사하므로 같은 dict 를
# 본다. `close` 도 비운다 (모든 세션이 지나는 자리다).
_SEEN_RESULT_SETS: ContextVar[dict[str, list[frozenset[str]]] | None] = ContextVar(
    "search_seen_result_sets", default=None)


def _seen_result_sets() -> dict[str, list[frozenset[str]]]:
    """이 세션의 결과집합 이력. `open` 없이 핸들러를 바로 부르는 경로(테스트)는 여기서 만든다."""
    seen = _SEEN_RESULT_SETS.get()
    if seen is None:
        seen = {}
        _SEEN_RESULT_SETS.set(seen)
    return seen

# 같은 집합이 몇 번째로 다시 나왔을 때부터 말해 주나. 2회째부터다 — 한 번 더 확인해 보는
# 것은 정상이고, 세 번째부터는 늦다(트레이스에서 13회까지 갔다).
_REPEAT_NOTE = (
    "⚠️ **직전에 나온 것과 같은 결과다.** 이 색인은 표현을 바꿔도 거의 같은 것을 돌려준다 "
    "— 질의를 더 바꾸지 말고, 후보를 `read` 로 읽어 판단한다. 읽어서 찾는 내용이 없으면 "
    "`create`·`edit` 로 넘어간다."
)


def reset_search_memory() -> None:
    """이 세션의 결과집합 이력을 새로 시작한다. 세션 경계(`LocalVaultFS.open`·`close`)에서 부른다.

    `clear()` 가 아니라 새 dict 를 넣는다 — 앞 세션에서 복사된 컨텍스트가 같은 dict 를 들고
    있을 수 있고, 그쪽을 비우면 안 된다.
    """
    _SEEN_RESULT_SETS.set({})


def _note_result_set(scope_key: str, matches: list[dict]) -> str:
    """이번 결과집합을 기록하고, 이미 나온 적 있으면 경고 문구를 돌려준다.

    주소 집합으로만 본다 — 청크가 달라도 같은 페이지들을 다시 받은 것이면 에이전트에게
    새 정보가 아니다.
    """
    addresses = frozenset(m["address"] for m in matches if m.get("address"))
    if not addresses:
        return ""
    seen = _seen_result_sets().setdefault(scope_key, [])
    repeated = addresses in seen
    seen.append(addresses)
    return _REPEAT_NOTE if repeated else ""


def _snippet(content: str, query: str) -> str:
    if not content:
        return "(빈 내용)"
    idx = content.lower().find(query.lower())
    if idx < 0:
        return content[: _CONTEXT_CHARS * 2].strip()
    start = max(0, idx - _CONTEXT_CHARS)
    end = min(len(content), idx + len(query) + _CONTEXT_CHARS)
    text = content[start:end].strip()
    return ("..." if start > 0 else "") + text + ("..." if end < len(content) else "")


class SearchHandler:
    def __init__(self, fs: VaultFS, scope: dict):
        self.fs = fs
        self.scope_id = str(scope["id"])
        self.scope_key = scope["scope_key"]

    async def browse(self, pattern: str, tags: list[str] | None) -> str:
        docs = await self.fs.list_documents(self.scope_id)
        if pattern not in MATCH_ALL:
            docs = [d for d in docs if glob_match(d["address"], pattern)]
        if tags:
            wanted = {t.lower() for t in tags}
            docs = [d for d in docs if wanted.issubset({t.lower() for t in (d.get("tags") or [])})]
        if not docs:
            return f"`{pattern}`에 해당하는 것이 {self.scope_key} 범위에 없다."

        sources = [d for d in docs if d["kind"] == "source"]
        pages = [d for d in docs if d["kind"] in ("page", "index")]

        lines = [f"**{self.scope_key}** 범위:\n"]
        if sources:
            lines.append(f"**원본문서 ({len(sources)}):**")
            for d in sources[:MAX_LIST]:
                lines.append(f"  {d['address']} — 각주에 쓸 문서명 `{d.get('original_file_name')}`")
            if len(sources) > MAX_LIST:
                lines.append(f"  ... {len(sources) - MAX_LIST}건 더")

        if pages:
            if sources:
                lines.append("")
            lines.append(f"**위키 ({len(pages)}페이지):**")
            by_category: dict[str, list[dict]] = {}
            for d in pages[:MAX_LIST]:
                by_category.setdefault(d.get("category") or "(미분류)", []).append(d)
            for category, group in sorted(by_category.items()):
                lines.append(f"  [{category}]")
                lines.extend(f"    {d['address']} — {label(d)}{_one_liner(d)}"
                             for d in group)
            if len(pages) > MAX_LIST:
                lines.append(f"  ... {len(pages) - MAX_LIST}건 더")
        return "\n".join(lines)

    async def search(self, query: str, pattern: str, tags: list[str] | None, limit: int) -> str:
        matches = await self.fs.search_chunks(
            self.scope_id, query, limit, self._kind_filter(pattern)
        )
        if pattern not in MATCH_ALL and ("*" in pattern or "?" in pattern):
            matches = [m for m in matches if glob_match(m["address"], pattern)]
        if tags:
            wanted = {t.lower() for t in tags}
            matches = [m for m in matches
                       if wanted.issubset({t.lower() for t in (m.get("tags") or [])})]
        # 질의 문자열을 남긴다 — 기본은 꺼져 있고 `--query-log` 를 준 세션에서만 쓴다
        # (`wiki_mcp/telemetry.py`). 필터를 거친 뒤 세는 이유는 에이전트가 실제로 본 건수가
        # 그것이기 때문이다. 0건도 남긴다 — 못 찾은 질의가 가장 중요한 신호다.
        record_search(query, len(matches), scope_key=self.scope_key)

        if not matches:
            return f"`{query}`에 해당하는 것이 {self.scope_key} 범위에 없다. {EMPTY_SEARCH_HINT}"

        repeat = _note_result_set(self.scope_key, matches)
        lines = [f"**{len(matches)}건** — `{query}`:\n"]
        if repeat:
            lines.append(repeat + "\n")
        # `origin` 이 없으면 과도기 push 경로다 — 지금까지처럼 한 덩어리로 보여준다.
        # 창구 경로에서만 나눈다 (설계 §7.1). 섞으면 에이전트가 자기 초안과 라이브를
        # 구분하지 못해 남의 페이지를 자기 것으로 착각한다.
        if not any("origin" in m for m in matches):
            lines.extend(self._match_lines(matches, query))
            return "\n".join(lines)

        work = [m for m in matches if m.get("origin") == "work"]
        live = [m for m in matches if m.get("origin") != "work"]
        if work:
            lines.append(f"**작업 중 ({len(work)}건)** — 이번 작업에서 쓴 것이다.\n")
            lines.extend(self._match_lines(work, query))
        if live:
            # **「이미 서비스 중이다」를 쓰지 않는다.** 그 문구는 「네가 찾는 내용이 여기
            # 있다」로 읽힌다. 색인은 bigram OR 이라 관련 낮은 것도 함께 걸리므로 그 단정이
            # 거의 항상 과하다 — 2026-08-06 트레이스에서 출장·식비 계열 15개 질의가 전부 이
            # 문구와 함께 `출장비(여비) 정산 안내` 를 받았는데 그 페이지에 식비 조항은 없었다
            # (그래서 추가하려던 것이다). 에이전트는 「있다는데 없네」를 반복하며 13번 재질의했다.
            lines.append(f"**반영된 위키 ({len(live)}건)** — 관련 있어 보이는 것이지 "
                         f"찾는 내용이 그 안에 있다는 뜻은 아니다. `read` 로 확인한다.\n")
            lines.extend(self._match_lines(live, query))
        return "\n".join(lines)

    def _match_lines(self, matches: list[dict], query: str) -> list[str]:
        """건별 렌더링. `search` 에 있던 루프를 그대로 옮긴 것이다 — 형식 변경 없음."""
        lines = []
        for m in matches:
            page = f" ({m['page']}쪽)" if m.get("page") else ""
            crumb = f"\n  {m['header_breadcrumb']}" if m.get("header_breadcrumb") else ""
            link = deep_link(self.scope_key, m["address"])
            lines.append(
                f"**{m['address']}**{page} — {label(m)} [보기]({link}){crumb}\n"
                f"```\n{_snippet(m.get('content', ''), query)}\n```\n"
            )
        return lines

    async def references(self, path: str, query: str) -> str:
        if query == "uncited":
            return await self._uncited()
        if query == "stale":
            return await self._stale()
        return await self._document_references(path)

    async def _uncited(self) -> str:
        """Sources no page cites.

        legacy FR-WIKI-009: an uploaded document that landed nowhere is silent data
        loss, and this is what surfaces it. A prompt variant in the earlier spike
        dropped a whole document and nothing noticed.
        """
        rows = await self.fs.find_uncited_sources(self.scope_id)
        if not rows:
            return "모든 원본문서가 최소 1개 위키에서 인용되고 있다."
        lines = [f"**인용되지 않은 원본문서 {len(rows)}건** — 어느 위키에도 반영되지 않았다:\n"]
        lines.extend(f"  {r['address']} — `{r.get('original_file_name')}`" for r in rows)
        return "\n".join(lines)

    async def _stale(self) -> str:
        rows = await self.fs.find_stale_pages(self.scope_id)
        if not rows:
            return "오래된 페이지 없음."
        lines = [f"**오래됐을 수 있는 페이지 {len(rows)}건** — 참조하는 페이지가 그 뒤에 바뀌었다:\n"]
        lines.extend(f"  {r['address']} ({r['title'] or r['address']}) — "
                     f"{r['stale_since'] or '?'} 이후" for r in rows)
        return "\n".join(lines)

    async def _document_references(self, path: str) -> str:
        if not path or path in MATCH_ALL:
            return ('references 모드는 `path`가 필요하다. 아니면 `query="uncited"` 또는 '
                    '`query="stale"`을 쓴다.')
        address = normalize_address(path)
        doc = await self.fs.get(self.scope_id, address) or \
            await self.fs.find_source(self.scope_id, address)
        if not doc:
            return f"`{address}`를 찾을 수 없다."

        forward = await self.fs.get_forward_references(self.scope_id, doc["address"])
        backlinks = await self.fs.get_backlinks(self.scope_id, doc["address"])
        lines = [f"**{label(doc)}의 관계** (`{doc['address']}`):\n"]

        cites = [r for r in forward if r["reference_type"] == "cites"]
        links = [r for r in forward if r["reference_type"] == "links_to"]
        if cites:
            lines.append(f"**인용 ({len(cites)}건):**")
            for r in cites:
                where = r.get("location") or (f"{r['page']}쪽" if r.get("page") else "")
                quote = f' — "{r["quote"]}"' if r.get("quote") else ""
                lines.append(f"  [^{r.get('footnote_label')}] {r.get('original_file_name')}"
                             f"{', ' + where if where else ''}{quote}")
        if links:
            lines.append(f"\n**연결 ({len(links)}페이지):**")
            lines.extend(f"  {r['address']} ({r['title'] or r['address']})" for r in links)
        if not forward:
            lines.append("나가는 관계 없음.")

        lines.append("")
        if backlinks:
            lines.append(f"**이 페이지를 참조하는 곳 ({len(backlinks)}):**")
            for r in backlinks:
                kind = "인용" if r["reference_type"] == "cites" else "링크"
                lines.append(f"  {r['address']} ({r['title'] or r['address']}) — {kind}")
        else:
            lines.append("들어오는 관계 없음 (고아 페이지).")
        return "\n".join(lines)

    def _kind_filter(self, pattern: str) -> str | None:
        if pattern in MATCH_ALL:
            return None
        normalized = pattern.lstrip("/")
        if normalized.startswith(("pages", "index")):
            return "wiki"
        if normalized.startswith("sources"):
            return "sources"
        return None


def register(mcp: FastMCP, get_scope_key, fs_factory) -> None:

    @mcp.tool(
        name="search",
        description=(
            "범위 안의 위키를 훑거나 검색한다. **위키 페이지 본문만 검색한다** — 원본문서는 "
            "이번 작업의 문서 하나뿐이고 `read`로 읽는다.\n\n"
            "모드:\n"
            "- list: 위키 목록 (카테고리별로 묶어 보여준다)\n"
            "- search: 위키 본문 전문 검색 (낱말 단위, 청크 단위라 어느 절에서 나왔는지까지 나온다)\n"
            "- references: 인용·연결 그래프 조회\n\n"
            "references 예:\n"
            '- `search(mode="references", path="pages/a3f2c1d4.md")` — 각주별 인용과 역참조\n'
            '- `search(mode="references", query="uncited")` — 어느 위키에도 반영 안 된 원본문서\n'
            '- `search(mode="references", query="stale")` — 오래됐을 수 있는 페이지\n\n'
            "`path`로 좁힌다: `pages/*`.\n\n"
            "**새 원본문서를 반영하기 전에 이 도구로 겹치는 페이지를 먼저 찾는다.** "
            "목록만 보고 판단하지 말고 후보는 `read`로 본문을 읽는다."
        ),
    )
    async def search(ctx: Context, scope: str,
                     mode: Literal["list", "search", "references"] = "list",
                     query: str = "", path: str = "*", tags: list[str] | None = None,
                     limit: int = 10) -> str:
        fs = fs_factory(get_scope_key(ctx))
        row = await fs.resolve_scope(scope)
        if not row:
            return f"범위 '{scope}'를 찾을 수 없다."
        handler = SearchHandler(fs, row)
        try:
            if mode == "list":
                return await handler.browse(path, tags)
            if mode == "search":
                if not query:
                    return "search 모드는 query가 필요하다."
                return await handler.search(query, path, tags, min(limit, MAX_SEARCH))
            return await handler.references(path, query)
        except VaultError as exc:
            return f"오류: {exc}"
