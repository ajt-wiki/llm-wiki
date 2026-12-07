"""작업 층 diff 를 계약 응답으로 바꾼다.

계약 모양을 아는 유일한 곳이다. `mcp/` 는 계약을 모르고 이 파일은 SQLite 를 모른다 —
`pending_changes()` 반환값이 둘 사이의 유일한 접점이다.

`pageKey` ↔ `tempWikiId`: 둘 다 "DB 행이 생기기 전에 이름을 발급한다"는 같은 발상이고,
계약은 그것을 파일명이 아니라 응답 안 참조로 표현한다. 그래서 매핑이 1:1 이고 커밋 시
파일명을 바꿀 일이 없다.

`indexEntries` 는 서버가 만든다 (점검 2026-12-07 항목 2). 예전에는 에이전트가 쓴 자유 형식
`index.md` 를 정규식으로 읽었고, 요약 없는 줄 하나가 빈 `summary` 가 돼 Spring 이 응답 전체를
`INVALID_RESPONSE` 로 버렸다 (실제 구성 11건 중 2건). 목차에서 빠진 페이지는 Spring 목차에서도
조용히 사라졌다 — Spring 은 항목 목록으로 목차를 통째로 바꾼다
(`WikiTransformationApplier.writeIndex`).
"""

from __future__ import annotations

import re

from wiki_mcp.tools.write import (SUMMARY_MAX_CHARS, TITLE_MAX_CHARS, default_description,
                                  extract_frontmatter_field, one_line, parse_frontmatter)
from wiki_mcp.vaultfs import INDEX_ADDRESS

from .schemas import (CategoryChange, Evidence, IndexEntry, RelationChange,
                      TransformResponse, WikiChange)

# 기존 목차의 항목 줄. Spring 이 렌더링한 꼴(`WikiIndex.java`: `- [제목](pages/{id}.md) — 요약`)
# 이고, 하이드레이션이 링크를 페이지 주소로 바꿔 둔다 (`spring.py.rewrite_index_links`).
_INDEX_LINE = re.compile(
    r"^\s*-\s*\[(?P<title>[^\]]+)\]\((?P<target>[^)\s]+?\.md)\)(?:\s+—\s+(?P<summary>.*?))?\s*$")

# 내부 변경 종류(`vaultfs.pending_changes` 의 `type`) → `WikiChange.action` 전송값.
# Spring `WikiTransformationApplier` 의 Wiki 변경 switch(ACTION_CREATE/UPDATE/DELETE)에
# `remove`·`merge` 케이스가 없다 — 그 둘은 다른 switch(관계 변경, ACTION_ADD/ACTION_REMOVE)
# 의 어휘를 그대로 물려받은 것이었고 Spring 쪽 페이지 삭제는 "delete"를 쓴다. 병합으로
# 사라지는 페이지도 Spring 입장에선 그 페이지를 지우는 것과 같다(`mergedIntoRef`는 Spring
# ACTION_DELETE 가 읽지 않는다) — 실기동에서 "지원하지 않는 Wiki 변경 동작입니다: remove"
# 로 job 이 통째로 실패하는 것을 확인했다. 계약에 `wikiChanges[].action` 허용값이 명시돼
# 있지 않아 생긴 드리프트 — 협의 전 임시 대응이고 MR 본문에 협의 항목으로 남긴다.
_WIKI_CHANGE_ACTION = {"create": "create", "update": "update",
                       "remove": "delete", "merge": "delete"}


def _page_key(address: str) -> str | None:
    if address.startswith("pages/") and address.endswith(".md"):
        return address[len("pages/"):-3]
    return None


class TempRefs:
    """`pageKey` → 계약 참조. 신규는 `wiki-temp-N`, 기존은 실제 `wikiId`."""

    def __init__(self) -> None:
        self._new: dict[str, str] = {}
        self._existing: dict[str, str] = {}

    def bind_existing(self, page_key: str, wiki_id: str) -> str:
        self._existing[page_key] = wiki_id
        return wiki_id

    def for_new_page(self, page_key: str) -> str:
        if page_key not in self._new:
            self._new[page_key] = f"wiki-temp-{len(self._new) + 1}"
        return self._new[page_key]

    def ref_for(self, page_key: str) -> str | None:
        return self._existing.get(page_key) or self._new.get(page_key)


def _first_present(*values: str | None, limit: int) -> str | None:
    """앞에서부터 한 줄로 접어(`one_line`) 비지 않는 첫 값. 모두 비면 `None`.

    Spring 은 공백뿐인 값도 비었다고 보고(`isBlank`), 요약이 500자를 넘거나 제목이 200자를
    넘으면 예외로 반영 전체를 되돌린다(`Wiki.changeSummary`·`requireTitle`). 줄바꿈은 렌더링된
    목차 줄을 깨 다음 실행의 `WikiIndex.parse` 가 그 항목을 못 읽는다. YAML `|` 블록
    description 이 실제로 줄바꿈을 싣는다.
    """
    for value in values:
        normalized = one_line(value or "", limit)
        if normalized:
            return normalized
    return None


def _previous_index(index_markdown: str) -> dict[str, tuple[str, str | None]]:
    """기존 목차의 페이지 주소 → `(제목, 요약)`, 목차 순서대로. 같은 주소는 처음 것만."""
    entries: dict[str, tuple[str, str | None]] = {}
    for line in index_markdown.splitlines():
        match = _INDEX_LINE.match(line)
        if not match:
            continue
        address = f"pages/{match.group('target').split('/')[-1]}"
        entries.setdefault(address, (match.group("title").strip(),
                                     (match.group("summary") or "").strip() or None))
    return entries


async def build_index_entries(fs, scope_id: str, refs: TempRefs,
                              changed: set[str]) -> list[IndexEntry]:
    """보이는 페이지 전부의 목차 항목. 지워지거나 병합된 페이지는 `list_documents` 에 없다.

    * `title` — 페이지 제목. `WikiChange.title` 과 같은 값이다
    * `summary` — frontmatter `description`. 없으면 이번 작업이 건드리지 않은 페이지는 기존
      목차의 요약을, 목차에 없으면 조회 API 목록의 요약(Spring `wiki.summary`)을 물려받는다 —
      조회 API 경로에서 안 읽은 페이지는 본문이 비어 있어 본문 첫 줄을 만들 수 없고, 그 자리에
      「제목 관련 내용.」을 내면 멀쩡한 요약을 덮는다. 예전 목차 버그로 Spring 목차에서 빠진
      페이지가 이 경로로 다시 실린다. 그것도 없으면 본문 첫 줄(`default_description`), 그것도
      비면 제목이다. **비는 경로가 없다** — Spring 은 빈 요약 하나로 응답 전체를 버린다
      (`RestClientAiClient.validateResponse`)
    * 순서 — 기존 목차 순서, 그 뒤에 목차에 없던 기존 페이지, 그 뒤에 새 페이지. 뒤의 둘은
      제목순이다

    참조를 못 얻는 페이지(라이브인데 `wikiId` 가 없는 행)는 Spring 이 가리킬 수 없으므로 뺀다.
    """
    index_row = await fs.get(scope_id, INDEX_ADDRESS)
    previous = _previous_index((index_row or {}).get("content") or "")
    rank = {address: position for position, address in enumerate(previous)}
    # 조회 API 경로(`FederatedVaultFS`)에만 있다. 로컬 경로는 라이브 본문이 다 있어 필요 없다.
    catalog = getattr(fs, "page_catalog", None)
    catalog_summary = ({entry["address"]: entry.get("description") for entry in catalog()}
                       if catalog else {})

    rows: list[tuple[tuple, IndexEntry]] = []
    for doc in await fs.list_documents(scope_id, with_content=True):
        key = _page_key(doc["address"])
        ref = refs.ref_for(key) if key else None
        if ref is None:
            continue
        address = doc["address"]
        content = doc.get("content") or ""
        meta = parse_frontmatter(content)
        old_title, old_summary = previous.get(address, (None, None))
        title = _first_present(doc.get("title"), extract_frontmatter_field(meta, "title"),
                               old_title, key, limit=TITLE_MAX_CHARS)
        inherited = (None, None) if address in changed else (old_summary,
                                                             catalog_summary.get(address))
        summary = _first_present(extract_frontmatter_field(meta, "description"), *inherited,
                                 default_description(content, title), title,
                                 limit=SUMMARY_MAX_CHARS)
        if address in rank:
            sort_key = (0, rank[address], "", "")
        else:
            sort_key = (1 if doc.get("wiki_id") else 2, 0, title, address)
        rows.append((sort_key, IndexEntry(wikiRef=ref, order=0, title=title, summary=summary)))

    rows.sort(key=lambda row: row[0])
    return [entry.model_copy(update={"order": order})
            for order, (_, entry) in enumerate(rows, start=1)]


class CategoryRefs:
    """카테고리 이름 → 계약 참조.

    이미 있는 이름은 그 `wikiCategoryId` 를 가리키고 `categoryChanges` 에 넣지 않는다.
    새 이름만 `create` + `tempCategoryId` 다.

    12건 측정에서 카테고리가 5개로 수렴했다. 기존 이름을 매번 `create` 로 내면 Spring 이
    같은 이름을 반복 생성해 그 수렴이 응답 층에서 무너진다. 카테고리는 에이전트가 관리하고
    관리자는 조회만 하므로(FR-WIKI-014, DR-019) 중복을 걸러낼 사람이 없다.
    """

    def __init__(self, current: dict[str, str] | None = None):
        self._current = {name: str(cid) for name, cid in (current or {}).items() if cid}
        self._created: dict[str, CategoryChange] = {}

    def ref_for(self, name: str) -> str:
        existing = self._current.get(name)
        if existing:
            return existing
        change = self._created.get(name)
        if change is None:
            change = CategoryChange(
                action="create", tempCategoryId=f"category-temp-{len(self._created) + 1}",
                name=name)
            self._created[name] = change
        return change.tempCategoryId

    def changes(self) -> list[CategoryChange]:
        return list(self._created.values())


async def build_response(fs, scope_id: str, *, summary: str,
                         current_categories: dict[str, str] | None = None,
                         ) -> TransformResponse:
    """Wiki-원본문서 관계(`wiki_document`)는 여기서 더 이상 relationChanges 로 내지 않는다
    (S15P11B106-157).

    Spring 은 evidence 를 `document_refs` 에 추가한다. 인용이 끊어진 항목을 걷어내는
    경로는 Spring 에 아직 없다 (별건) — 하지만 `wikiChanges[].evidence` 가 갱신된 인용
    목록을 그대로 실어 매 요청마다 이번 문서와의 연결을 다시 알리므로, 떨어진 각주를
    별도 `remove` 로 알릴 필요는 없다.
    """
    changes = await fs.pending_changes(scope_id)

    refs = TempRefs()
    # 먼저 참조를 전부 확정한다 — relationChanges 가 다른 변경을 가리킬 수 있다.
    for change in changes:
        key = _page_key(change["address"])
        if not key:
            continue
        if change.get("wikiId"):
            refs.bind_existing(key, str(change["wikiId"]))
        else:
            refs.for_new_page(key)
    # 라이브에만 있는 페이지도 목차에 싣는다.
    for row in await fs.list_documents(scope_id):
        key = _page_key(row["address"])
        if key and row.get("wiki_id") and not refs.ref_for(key):
            refs.bind_existing(key, str(row["wiki_id"]))

    wiki_changes: list[WikiChange] = []
    relations: list[RelationChange] = []
    # 이번 응답에서 지워지는 Wiki 의 참조값 — 관계의 대상으로도 보내지 않는다(아래 루프 주석).
    gone = {refs.ref_for(_page_key(change["address"]) or "") for change in changes
            if change["type"] in ("remove", "merge") and _page_key(change["address"])}
    categories = CategoryRefs(current_categories)

    for change in changes:
        key = _page_key(change["address"])
        if key is None:
            continue                      # index.md 는 서버가 만든 indexEntries 로 대신한다
        ref = refs.ref_for(key)
        is_new = not change.get("wikiId")
        evidence = [Evidence(**e) for e in change.get("evidence") or []]

        row = await fs.get(scope_id, change["address"])
        category_ref = (categories.ref_for(change["category"])
                        if change.get("category") else None)
        wiki_changes.append(WikiChange(
            action=_WIKI_CHANGE_ACTION[change["type"]],
            tempWikiId=ref if is_new else None,
            wikiId=None if is_new else ref,
            # 신규에만 실어 보낸다 (I1). 기존 위키의 실제 `wiki_path` 는 Spring 만 알고,
            # 여기 있는 값은 이번 세션의 하이드레이션 주소(`pages/{wikiId}.md`)일 뿐이다 —
            # 그것을 되돌려주면 Spring 이 DR-016 컬럼을 덮어써 그 위키 파일이 404 가 된다.
            wikiPath=(change.get("wikiPath") if change["type"] == "create" else None),
            title=change.get("title"),
            contentMarkdown=(row or {}).get("content"),
            wikiCategoryRef=category_ref,
            mergedIntoRef=(refs.ref_for(_page_key(change["mergedInto"]) or "")
                           if change.get("mergedInto") else None),
            evidence=evidence,
        ))

        # 지워지는(삭제·병합) 페이지가 낀 관계는 보내지 않는다. Spring 은 wikiChanges(삭제 포함)를
        # 먼저 반영한 뒤 relationChanges 를 반영하고, 관계의 Wiki 를 못 찾으면 요청 전체를 거절한다
        # (`WikiTransformationApplier.applyRelationChanges`). 지운 Wiki 를 가리키던 참조는 Spring 이
        # 스스로 지운다(`removeDanglingWikiRefs`). 2026-12-07 실측: 병합 수정이 흡수된 페이지의
        # `remove` 관계 때문에 「같은 Wiki 공간에서 찾을 수 없는 Wiki입니다」 500 으로 실패했다.
        if change["type"] in ("remove", "merge"):
            continue
        action = "add"
        # Wiki-원본문서 관계(`wiki_document`)는 더 이상 여기서 내지 않는다
        # (S15P11B106-157) — `wikiChanges[].evidence` 가 같은 정보를 나르고
        # `originDocumentId` 를 항상 포함해 evidence 가 비어도 이번 문서와의 연결이
        # 보장된다. `relationChanges` 는 이제 위키↔위키(`wiki_wiki`) 전용이다.
        for edge in await fs.get_forward_references(scope_id, change["address"]):
            if edge["reference_type"] != "links_to":
                continue
            # `get_forward_references()` 는 **대상** 문서 행을 조인해 주므로 그 주소의 컬럼
            # 이름은 `address` 다 (`mcp/vaultfs/local.py` 의 SELECT). `target_address` 는
            # `document_references` 테이블의 컬럼명이고 이 결과에는 없다 — 그 이름을 읽던
            # 앞 판본은 **인라인 위키 링크가 있는 페이지마다 KeyError** 로 조립을 500 으로
            # 만들었다(`failureStage: assemble`). `get_backlinks`·`search.py`·
            # `references.py` 도 전부 `address` 를 읽는다.
            target = refs.ref_for(_page_key(edge["address"]) or "")
            if target and target not in gone:
                relations.append(RelationChange(action=action, type="wiki_wiki",
                                                sourceWikiRef=ref, targetWikiRef=target))

    # 페이지 변경이 없으면 목차를 보내지 않는다. Spring 은 빈 목록이면 기존 목차를 그대로
    # 두고(`survivingPreviousEntries`) 범위 버전도 올리지 않는다 — 무변경 재투입(FR-DOC-012)이
    # 같은 범위의 다른 작업을 `scope_changed` 로 떨어뜨리지 않는다.
    changed = {change["address"] for change in changes if _page_key(change["address"])}
    index_entries = (await build_index_entries(fs, scope_id, refs, changed)
                     if changed else [])
    return TransformResponse(
        summary=summary,
        categoryChanges=categories.changes(),
        wikiChanges=wiki_changes,
        relationChanges=_dedupe(relations),
        indexEntries=index_entries,
    )


def _dedupe(relations: list[RelationChange]) -> list[RelationChange]:
    seen, out = set(), []
    for relation in relations:
        key = (relation.action, relation.type, relation.sourceWikiRef,
               relation.targetWikiRef)
        if key not in seen:
            seen.add(key)
            out.append(relation)
    return out
