# -*- coding: utf-8 -*-
"""Spring `wiki_search_chunk` 의 PostgreSQL `pg_bigm` 검색 측정.

`evaluate_sqlite.py` 의 짝이다. 그쪽은 **AI 서버의 SQLite FTS5** 를 재고 이쪽은 **Spring 의
PostgreSQL 전문검색**을 잰다. 같은 코퍼스·같은 질의 40건을 쓰지만 **두 표의 수치를 나란히
두지 않는다** — 색인 대상도 질의 경로도 다르다. MySQL `ngram` 시절 `../INDEX.md` 의
「MySQL 8.4.11 `ngram`」 표가 있던 자리를 대신한다.

스키마와 질의는 **운영 코드 그대로**다.

- 스키마: `docs/db/erd.sql` 을 그대로 먹인다. 손으로 옮겨 적지 않는다.
- 질의: `WikiSearchChunkRepository.searchByScopeKey` 와 같은 SQL 이다. 2026-12-07 부터
  구현은 「낱말 OR (구현)」이다 — 낱말별 `LIKE ANY` + `bigm_similarity` 순.
  그 전 구현은 「LIKE phrase」(`content LIKE :pattern` + `bigm_similarity` 순)였다.

그래서 여기 수치는 "배포되는 경로" 의 수치다.

실행:

    # 1. pg_bigm 이 든 PostgreSQL 을 띄운다 (docker/postgres/Dockerfile)
    docker build -t ajt-postgres-bigm docker/postgres
    docker run -d --name ajt-eval -p 55432:5432 \\
        -e POSTGRES_PASSWORD=eval -e POSTGRES_USER=ajt -e POSTGRES_DB=ajt \\
        -v "$PWD/docs/db/erd.sql:/docker-entrypoint-initdb.d/01-schema.sql:ro" \\
        ajt-postgres-bigm

    # 2. 측정
    cd ai && uv run python experiments/corpus-ko/evaluate_postgres.py
    cd ai && uv run python experiments/corpus-ko/evaluate_postgres.py --split all

**`--split test` 는 판정할 때 한 번만 쓴다.** 보고 나서 구현을 고쳤으면 그 질의는 dev 로
강등해야 한다 (`README.md` 「dev / test」).

수치를 적을 때 세 가지를 함께 적는다 — 색인 방식 · 질의 방식 · 어느 분할.
"""

from __future__ import annotations

import argparse
import json
import re
import sys
import time
import unicodedata
from pathlib import Path

import psycopg

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[2]
sys.path.insert(0, str(HERE.parents[1] / "src"))

from wiki_mcp.services.chunker import chunk_text  # noqa: E402

DEFAULT_DSN = "postgresql://ajt:eval@localhost:55432/ajt"
SCOPE_KEY = "EVAL"

WORD_RE = re.compile(r"[0-9A-Za-z가-힣]+")


def nfc(text: str) -> str:
    """NFC 정규화. 한글은 조합형·완성형 두 표현이 있어 정규화하지 않으면 같은 글자가
    다른 바이트로 저장되고 LIKE 가 조용히 어긋난다."""
    return unicodedata.normalize("NFC", text)


def words(text: str) -> list[str]:
    return WORD_RE.findall(nfc(text))


def like_escape(value: str) -> str:
    """`InternalWikiQueryService.likePattern` 과 같은 이스케이프."""
    return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")


# --- 질의 방식 ------------------------------------------------------------
#
# 각 함수는 (WHERE 절, 파라미터) 를 돌려준다. scope_key 조건과 ORDER BY 는 공통이다.


def q_phrase(query: str):
    """질의 전체를 한 덩어리 부분문자열로. PostgreSQL 이관 직후의 구현이다.

    MySQL 시절 `quotePhrase()` 가 boolean mode 의 phrase 로 묶던 것과 같은 의미다 —
    연속 부분문자열 일치.
    """
    return "content LIKE %s ESCAPE '\\'", [f"%{like_escape(nfc(query))}%"]


def q_word_and(query: str):
    """어절을 전부 요구한다(AND). MySQL `boolean +req` 자리다."""
    terms = words(query)
    if not terms:
        return "FALSE", []
    clause = " AND ".join(["content LIKE %s ESCAPE '\\'"] * len(terms))
    return clause, [f"%{like_escape(t)}%" for t in terms]


def q_word_or(query: str):
    """어절 중 하나라도 맞으면(OR). **구현이 쓰는 방식**이다.

    `InternalWikiQueryService.wordLikePatterns` + `content like any (...)` 와 같은 의미다
    (S15P11B106-261 의 어절 분리를 pg_bigm 으로 옮긴 것, 2026-12-14 병합).
    """
    terms = words(query)
    if not terms:
        return "FALSE", []
    clause = " OR ".join(["content LIKE %s ESCAPE '\\'"] * len(terms))
    return f"({clause})", [f"%{like_escape(t)}%" for t in terms]


PRODUCTION_WORD_RE = re.compile(r"[^\W_]+")  # Java `[^\p{L}\p{N}]+` 로 자른 낱말
PRODUCTION_MAX_WORDS = 16


def production_patterns(query: str) -> str:
    """`WikiSearchChunkRepository.likePatterns` 를 그대로 옮긴 것."""
    found = list(dict.fromkeys(PRODUCTION_WORD_RE.findall(nfc(query))))[:PRODUCTION_MAX_WORDS]
    return "\n".join(f"%{w}%" for w in found)


def q_word_or_production(query: str):
    """**구현이 쓰는 방식** (2026-12-07~). 낱말 중 하나라도 맞으면 찾는다. SQL 은
    `searchByScopeKey` 와 글자 그대로 같다. 「LIKE 어절 OR」과 의미가 같아 같은 값이 나와야 한다."""
    return "content LIKE ANY (string_to_array(%s, chr(10)))", [production_patterns(query)]


STRATEGIES = {
    "LIKE phrase (이관 직후)": q_phrase,
    "LIKE 어절 AND": q_word_and,
    "LIKE 어절 OR": q_word_or,
    "낱말 OR (구현)": q_word_or_production,
}


# --- 코퍼스 ---------------------------------------------------------------


def load_pages() -> dict[str, str]:
    return {p.stem: p.read_text(encoding="utf-8")
            for p in sorted((HERE / "pages").glob("*.md"))}


def load_queries(split: str) -> list[dict]:
    data = json.loads((HERE / "queries.json").read_text(encoding="utf-8"))
    if split == "all":
        return data["dev"] + data["test"]
    return data[split]


def title_of(markdown: str) -> str:
    return markdown.split("\n")[1].replace("title:", "").strip()


def mark_body_only(queries: list[dict], titles: dict[str, str]) -> None:
    """제목만으로 맞출 수 있는 질의를 표시한다. 제목은 짧아 조사가 붙지 않으므로
    분리하지 않으면 본문 검색이 실제로 되는지 알 수 없다."""
    for item in queries:
        item["body_only"] = not any(
            all(w in words(titles[g]) for w in words(item["query"]))
            for g in item["gold"])


def build_index(conn, pages: dict[str, str]) -> tuple[float, int, dict[int, str]]:
    """`docs/db/erd.sql` 의 실제 테이블에 코퍼스를 색인한다.

    페이지 하나를 wiki 하나로 본다. 정답 라벨이 페이지 단위이므로 `wiki_id` ↔ 페이지가
    1:1 이어야 결과를 접을 수 있다.
    """
    page_of: dict[int, str] = {}
    with conn.cursor() as cur:
        cur.execute("DELETE FROM wiki_search_chunk WHERE scope_key = %s", (SCOPE_KEY,))
        cur.execute("DELETE FROM wiki WHERE scope_key = %s", (SCOPE_KEY,))
        cur.execute("DELETE FROM wiki_category WHERE scope_key = %s", (SCOPE_KEY,))
        cur.execute("DELETE FROM wiki_scope WHERE scope_key = %s", (SCOPE_KEY,))
        cur.execute(
            "INSERT INTO wiki_scope (scope_key, visibility_type, index_path)"
            " VALUES (%s, 'ALL', %s)", (SCOPE_KEY, f"/{SCOPE_KEY}/index.md"))
        cur.execute(
            "INSERT INTO wiki_category (scope_key, name) VALUES (%s, 'eval')"
            " RETURNING wiki_category_id", (SCOPE_KEY,))
        category_id = cur.fetchone()[0]

        started = time.perf_counter()
        chunks = 0
        for key, markdown in pages.items():
            cur.execute(
                "INSERT INTO wiki (wiki_category_id, scope_key, title, wiki_path, content_hash)"
                " VALUES (%s, %s, %s, %s, '') RETURNING wiki_id",
                (category_id, SCOPE_KEY, title_of(markdown), f"/{SCOPE_KEY}/{key}.md"))
            wiki_id = cur.fetchone()[0]
            page_of[wiki_id] = key
            for index, chunk in enumerate(chunk_text(markdown)):
                cur.execute(
                    "INSERT INTO wiki_search_chunk"
                    " (wiki_id, scope_key, chunk_index, breadcrumb, content, content_hash)"
                    " VALUES (%s, %s, %s, %s, %s, '')",
                    (wiki_id, SCOPE_KEY, index, chunk.header_breadcrumb, nfc(chunk.content)))
                chunks += 1
        conn.commit()
        # GIN 인덱스가 실제로 서비스하도록 통계를 갱신한다. 안 하면 플래너가 순차 스캔을
        # 고르고 질의 시간이 인덱스 성능을 말하지 않는다.
        cur.execute("ANALYZE wiki_search_chunk")
        conn.commit()
    return time.perf_counter() - started, chunks, page_of


def search(conn, to_query, query: str, page_of: dict[int, str], k: int = 20) -> list[str]:
    """운영 쿼리와 같은 모양으로 조회한 뒤 페이지 단위로 접어 상위 k 개.

    정답 라벨이 페이지 단위라 청크가 아니라 페이지를 센다.
    """
    clause, params, *rest = to_query(query)
    order, order_params = rest if rest else ("", [])
    sql = (
        "SELECT wiki_id FROM wiki_search_chunk"
        f" WHERE scope_key = %s AND {clause}"
        f" ORDER BY {order}bigm_similarity(content, %s) DESC, wiki_id ASC, chunk_index ASC"
        " LIMIT %s")
    with conn.cursor() as cur:
        cur.execute(sql, [SCOPE_KEY, *params, *order_params, nfc(query), k * 8])
        rows = cur.fetchall()
    seen: set[str] = set()
    out: list[str] = []
    for (wiki_id,) in rows:
        page = page_of[wiki_id]
        if page not in seen:
            seen.add(page)
            out.append(page)
    return out[:k]


def score(conn, to_query, subset: list[dict], page_of) -> tuple:
    r5 = r20 = p5 = mrr = 0.0
    zero = 0
    elapsed = 0.0
    for item in subset:
        gold = set(item["gold"])
        started = time.perf_counter()
        top = search(conn, to_query, item["query"], page_of)
        elapsed += time.perf_counter() - started
        if not top:
            zero += 1
        hit5 = set(top[:5]) & gold
        hit20 = set(top[:20]) & gold
        r5 += len(hit5) / len(gold)
        r20 += len(hit20) / len(gold)
        p5 += len(hit5) / 5
        for rank, page in enumerate(top, 1):
            if page in gold:
                mrr += 1 / rank
                break
    n = len(subset)
    return r5 / n, r20 / n, p5 / n, mrr / n, zero, elapsed / n * 1000


def connect(dsn: str):
    try:
        conn = psycopg.connect(dsn, client_encoding="UTF8")
    except psycopg.OperationalError as exc:
        sys.exit(
            f"PostgreSQL 에 붙지 못했다: {exc}\n"
            f"DSN: {dsn}\n\n"
            "pg_bigm 이 든 서버를 먼저 띄운다 (저장소 루트에서):\n"
            "  docker build -t ajt-postgres-bigm docker/postgres\n"
            "  docker run -d --name ajt-eval -p 55432:5432 \\\n"
            "    -e POSTGRES_PASSWORD=eval -e POSTGRES_USER=ajt -e POSTGRES_DB=ajt \\\n"
            '    -v "$PWD/docs/db/erd.sql:/docker-entrypoint-initdb.d/01-schema.sql:ro" \\\n'
            "    ajt-postgres-bigm")
    with conn.cursor() as cur:
        cur.execute("SELECT extversion FROM pg_extension WHERE extname = 'pg_bigm'")
        row = cur.fetchone()
        if row is None:
            sys.exit("이 서버에 pg_bigm 확장이 없다. docker/postgres 이미지로 띄웠는지 확인한다.")
        # 이중 인코딩은 조용히 실패한다 — MySQL 시절 첫 측정 전체를 이것 때문에 폐기했다.
        cur.execute("SHOW server_encoding")
        encoding = cur.fetchone()[0]
        if encoding.upper() not in {"UTF8", "UTF-8"}:
            sys.exit(f"server_encoding 이 {encoding} 다. UTF8 이어야 한국어가 온전히 저장된다.")
    return conn, row[0]


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--split", choices=["dev", "test", "all"], default="dev",
                        help="test 는 판정용이다 — 한 번만 본다")
    parser.add_argument("--dsn", default=DEFAULT_DSN)
    args = parser.parse_args()

    conn, bigm_version = connect(args.dsn)

    pages = load_pages()
    queries = load_queries(args.split)
    mark_body_only(queries, {k: title_of(v) for k, v in pages.items()})

    index_seconds, chunks, page_of = build_index(conn, pages)

    total_chars = sum(len(v) for v in pages.values())
    body_only = [q for q in queries if q["body_only"]]
    exact = [q for q in queries if q["kind"] == "exact"]
    para = [q for q in queries if q["kind"] == "para"]

    print(f"PostgreSQL · pg_bigm {bigm_version} · 스키마 {REPO / 'docs/db/erd.sql'}")
    print(f"코퍼스 {len(pages)}장 · 평균 {total_chars // len(pages):,}자 "
          f"· 총 {total_chars:,}자 · 청크 {chunks} · 색인 {index_seconds * 1000:.0f}ms")
    print(f"질의 {len(queries)}개 [{args.split}] — 정확어 {len(exact)} · "
          f"자연어 {len(para)} · 본문 전용 {len(body_only)}\n")

    header = (f"{'질의 방식':<20}{'R@5':>6}{'R@20':>6}{'P@5':>6}{'MRR':>6}{'0건':>5}"
              f"{'│':>3}{'정확어R@5':>10}{'자연어R@5':>10}"
              f"{'│':>3}{'본문R@5':>8}{'│':>3}{'질의ms':>8}")
    print(header)
    print("-" * len(header))
    for name, to_query in STRATEGIES.items():
        overall = score(conn, to_query, queries, page_of)
        print(f"{name:<20}{overall[0]:>6.2f}{overall[1]:>6.2f}{overall[2]:>6.2f}"
              f"{overall[3]:>6.2f}{overall[4]:>5}"
              f"{'│':>3}{score(conn, to_query, exact, page_of)[0]:>10.2f}"
              f"{score(conn, to_query, para, page_of)[0]:>10.2f}"
              f"{'│':>3}{score(conn, to_query, body_only, page_of)[0]:>8.2f}"
              f"{'│':>3}{overall[5]:>8.2f}")

    print("\n* 본문R@5 = 제목에 질의어가 없는 질의만 — 본문 검색이 실제로 되는지")
    print("* evaluate_sqlite.py 의 표와 나란히 두지 않는다 — 색인 대상도 질의 경로도 다르다")
    print("* 절대 수치를 목표로 쓰지 않는다. 라벨이 블라인드 재라벨되지 않았다 (README)")
    conn.close()


if __name__ == "__main__":
    main()
