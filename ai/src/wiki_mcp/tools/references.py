"""Parse citations and cross-links out of page content, store them as edges.

From lucas-llmwiki `mcp/tools/references.py`. Two changes, both measured:

  * **One edge per footnote.** Upstream deduped by (target, type), so a page
    citing one source at thirteen different places produced one edge and the
    locations survived only as body text. A citation preview needs the location,
    so it has to be in the graph.
  * **The location is kept.** Upstream treated everything after ` — ` as
    commentary and discarded it; opus writes the verbatim quote there, which is
    the most useful anchor there is — it lets the frontend highlight the exact
    sentence in the source, and lets lint verify the claim against it
    (FR-WIKI-001, NFR-AI-001).

The edges stay directed here (`cites`, `links_to`). legacy DR-002's undirected
`wiki_refs` / `document_refs` JSON is the projection the backend writes from them.
"""

from __future__ import annotations

import logging
import re
from collections.abc import Callable

from wiki_mcp.vaultfs import PAGES_PREFIX, VaultFS

from .helpers import normalize_address

logger = logging.getLogger(__name__)

_CITATION_RE = re.compile(r"^\[\^([^\]]+)\]:\s*(.+)$", re.MULTILINE)
# group 1 = 링크 글자, group 2 = 대상. `parse_wiki_links`(lint·참조 그래프)와
# `rewrite_wiki_links`(반영 게이트의 링크 고치기)가 같은 식으로 링크를 찾는다.
_WIKI_LINK_RE = re.compile(r"(?<!!)\[([^\]]*)\]\(([^)]+)\)")
_PAGE_RE = re.compile(r"^(?:p\.?\s*(\d+)|(\d+)\s*(?:쪽|페이지|p))$", re.IGNORECASE)
# Double quotes only. An apostrophe must not close a quotation: with `'` in the
# character class, `"We don't think..."` parsed as `We don` and
# `"...any of PostHog's IP"` as `...any of PostHog`. English sources hit this
# almost every time, and the truncated quote then fails verification.
#
# Greedy to the *last* quote mark on the line, not the next one: a verbatim
# excerpt sometimes contains its own quoted term (`"...not after a "probation
# period" or similar"`, 08-compensation.md 실측 2026-08-02). A non-greedy match
# stopped at the first inner quote and truncated the citation mid-sentence,
# which then failed `citation-quote-not-found` for a quote that was actually
# correct. One footnote definition is one line, so spanning to the line's last
# quote mark does not risk merging two unrelated citations. A footnote that
# introduces a table quotes several sentences (`"…" "…"`, 2026-12-18 job 6);
# the match then spans all of them and `lint._quote_missing` splits them again.
_QUOTE_RE = re.compile(r"[\"“”](.{4,})[\"“”]")

# 반영 게이트가 남은 근거 오류의 각주 정의 줄 끝에 붙이는 표시 (`wiki_api/session.py._mark_unverified`).
# 문구는 2026-12-07 사용자 결정이다. 근거의 일부가 아니므로 `parse_citation` 이 떼고 읽는다 —
# 안 떼면 위치·문서명에 섞여 `evidence` 의 위치 문자열을 오염시키고, 다음 lint 가 그 위치를
# 또 못 찾는다. 의존 방향(`wiki_api → wiki_mcp`) 때문에 정의를 여기 둔다.
UNVERIFIED_MARK = "(원문 확인 필요)"


def parse_citation(raw: str) -> dict:
    """Split a footnote definition into its parts.

        인사규정.pdf, 3장 휴가 — "입사일을 기준으로 산정한다"
        -> {name: '인사규정.pdf', page: None, location: '3장 휴가',
            quote: '입사일을 기준으로 산정한다'}

    A page marker (`p.3`, `12쪽`) becomes `page`; anything else stays `location`.
    A trailing `UNVERIFIED_MARK` is dropped first — it is a review flag, not evidence.
    """
    text = raw.strip().removesuffix(UNVERIFIED_MARK).rstrip().strip("*")
    link_match = re.match(r"\[([^\]]+)\]\([^)]*\)(.*)$", text)
    if link_match:
        text = f"{link_match.group(1)}{link_match.group(2)}"

    quote = None
    quote_match = _QUOTE_RE.search(text)
    if quote_match:
        quote = quote_match.group(1).strip()
        text = text[: quote_match.start()].strip()
    # A dash separated the quote (or a note) from the reference. `\s*` on the
    # right, not `\s+`: once the quote is removed the dash is the last character,
    # and requiring whitespace after it left `3장 휴가 —` as the location.
    # Whitespace is still required on the left, so `3-1절` stays intact.
    text = re.split(r"\s+[-–—]\s*", text, maxsplit=1)[0].strip().rstrip(",").strip()

    name, _, tail = text.partition(",")
    location = tail.strip()

    page = None
    page_match = _PAGE_RE.match(location)
    if page_match:
        page = int(page_match.group(1) or page_match.group(2))
        location = ""
    return {"name": name.strip(), "page": page, "location": location, "quote": quote}


def parse_wiki_links(content: str) -> list[str]:
    """Addresses of internal wiki links in a body.

    Relative resolution is gone with the category directories: every page sits in
    `pages/`, so a link is `](a3f2c1d4.md)` or `](pages/a3f2c1d4.md)`.
    """
    addresses = []
    for match in _WIKI_LINK_RE.finditer(content):
        address = _internal_address(match.group(2))
        if address:
            addresses.append(address)
    return addresses


def _internal_address(href: str) -> str | None:
    """내부 위키 링크면 그 주소, 외부 링크·앵커·이미지면 None."""
    if href.startswith(("http", "#", "mailto:", "data:")):
        return None
    if re.search(r"\.(png|jpg|jpeg|gif|webp|svg)$", href, re.IGNORECASE):
        return None
    return normalize_address(href.split("#", 1)[0]) or None


def rewrite_wiki_links(content: str, targets: set[str],
                       resolve: Callable[[str], str | None],
                       ) -> tuple[str, list[tuple[str, str | None]]]:
    """주소가 `targets` 에 드는 내부 링크를 고친다. 반영 게이트가 깨진 링크에 쓴다.

    `resolve(링크 글자)` 가 주소를 주면 대상을 그 주소로 바꾸고, None 이면 링크를 풀어 글자만
    남긴다. 바꾼 대상은 원래 쓴 꼴을 따른다 — `](pages/x.md)` 는 `pages/` 를 붙인 채,
    `](x.md)` 는 키만 (`normalize_address` 가 둘을 같은 페이지로 읽는다). 외부 링크·이미지는
    `parse_wiki_links` 와 같은 규칙으로 건너뛴다.

    돌려주는 것: (새 본문, [(옛 대상, 새 대상 또는 풀었으면 None)]).
    """
    repairs: list[tuple[str, str | None]] = []

    def fix(match: re.Match) -> str:
        text, href = match.group(1), match.group(2)
        if _internal_address(href) not in targets:
            return match.group(0)
        address = resolve(text)
        if address is None:
            repairs.append((href, None))
            return text
        new_href = _in_the_same_form(href, address)
        repairs.append((href, new_href))
        return f"[{text}]({new_href})"

    return _WIKI_LINK_RE.sub(fix, content), repairs


def _in_the_same_form(href: str, address: str) -> str:
    path, hash_mark, fragment = href.partition("#")
    stripped = path.strip()
    lead = stripped[: len(stripped) - len(stripped.lstrip("/"))]
    if not stripped.lstrip("/").startswith(PAGES_PREFIX):
        address = address.removeprefix(PAGES_PREFIX)
    return f"{lead}{address}{hash_mark}{fragment}"


async def build_edges(fs: VaultFS, scope_id: str, source_address: str,
                      content: str) -> list[dict]:
    """Resolve every footnote and body link to an edge. Unresolvable ones are
    dropped here and reported by lint, which can explain why."""
    edges: list[dict] = []

    for footnote, raw in _CITATION_RE.findall(content):
        parsed = parse_citation(raw)
        target = await fs.find_source(scope_id, parsed["name"])
        if not target or target["address"] == source_address:
            continue
        edges.append({
            "targetAddress": target["address"], "type": "cites", "footnote": footnote,
            "location": parsed["location"] or None, "quote": parsed["quote"],
            "page": parsed["page"],
        })

    seen = set()
    for address in parse_wiki_links(content):
        # 주소가 실재하는지만 본다. `fs.get` 을 쓰면 안 된다 — 원격 구현체에서 링크
        # 대상마다 본문 조회가 나가 사슬로 이어진 위키 전체를 당긴다 (S15P11B106-151).
        target = await fs.resolve_address(scope_id, address)
        if not target or target["address"] == source_address or target["address"] in seen:
            continue
        seen.add(target["address"])
        edges.append({"targetAddress": target["address"], "type": "links_to",
                      "footnote": None, "location": None, "quote": None, "page": None})
    return edges


async def sync_references(fs: VaultFS, scope_id: str, source_address: str,
                          content: str) -> None:
    edges = await build_edges(fs, scope_id, source_address, content)
    await fs.replace_references(scope_id, source_address, edges)
    await fs.propagate_staleness(scope_id, source_address)
    logger.info(
        "references %s: cites %d, links %d",
        source_address,
        sum(1 for e in edges if e["type"] == "cites"),
        sum(1 for e in edges if e["type"] == "links_to"),
    )


async def backlinks_summary(fs: VaultFS, scope_id: str, address: str) -> str:
    """Appended when reading a page so the incoming graph is visible."""
    rows = await fs.get_backlinks(scope_id, address)
    if not rows:
        return ""
    lines = [f"\n---\n**이 페이지를 참조하는 곳 ({len(rows)}):**"]
    for r in rows:
        kind = "인용" if r["reference_type"] == "cites" else "링크"
        lines.append(f"  - {r['address']} ({r['title'] or r['address']}) — {kind}")
    return "\n".join(lines)
