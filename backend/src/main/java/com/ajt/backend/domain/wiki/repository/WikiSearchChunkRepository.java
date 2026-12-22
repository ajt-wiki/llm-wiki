package com.ajt.backend.domain.wiki.repository;

import com.ajt.backend.domain.wiki.model.WikiSearchChunk;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Wiki 본문에서 파생한 전문 검색 청크 저장소입니다. */
public interface WikiSearchChunkRepository extends JpaRepository<WikiSearchChunk, Long> {

    /**
     * 수정(S15P11B106-173): 파생 삭제에서 <b>벌크 삭제</b>로 바꿉니다.
     *
     * <p>파생 삭제는 DELETE 를 영속성 컨텍스트의 액션 큐에 쌓기만 하고, Hibernate 는 flush 때
     * <b>INSERT 를 DELETE 보다 먼저</b> 실행한다. 그래서 재색인
     * ({@code WikiSearchIndexer.replace})에서 옛 청크가 아직 있는 상태로 새 청크가 들어가
     * {@code uk_wiki_search_chunk (wiki_id, chunk_index)} 에 걸렸다.
     *
     * <p>{@code flushAutomatically} 로 앞선 변경을 먼저 반영하고 DELETE 를 곧바로 DB 에 보낸다.
     * <b>{@code clearAutomatically} 는 쓰지 않는다</b> — 컨텍스트를 비우면 호출자가 들고 있는
     * {@code Wiki} 가 detached 가 되어 뒤따르는 {@code changeContentHash}·{@code markSearchIndexed}
     * 가 저장되지 않는다.
     */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query("delete from WikiSearchChunk chunk where chunk.wikiId = :wikiId")
    void deleteByWikiId(@Param("wikiId") long wikiId);

    /** {@link #likePatterns} 가 패턴 사이에 넣는 구분자. 낱말은 글자·숫자뿐이라 낱말 안에 없다. */
    String PATTERN_SEPARATOR = "\n";

    /** 낱말 수 상한. 문장을 통째로 넣어도 질의가 커지지 않게 한다. */
    int MAX_WORDS = 16;

    /**
     * 한국어 낱말 검색 (PostgreSQL {@code pg_bigm}).
     *
     * <p>질의를 낱말로 나눠 <b>어느 하나라도</b> 들어 있는 청크를 찾고 {@code bigm_similarity}
     * 순으로 돌려준다. 질의 전체를 한 덩어리 {@code LIKE '%...%'} 로 찾으면 붙어 있는 구절만
     * 맞아서, 에이전트가 쓰는 "복무규정 제5조 연차일수" 같은 여러 낱말 질의가 0건이 되고
     * 검색을 되풀이하다 턴 한도에 걸렸다 (2026-12-07 실측, {@code GraphRecursionError}).
     *
     * <p>근거: {@code ai/experiments/INDEX.md} 「PostgreSQL pg_bigm 1.2 — 질의 방식」, 질의 40건.
     * 구절 R@5 0.47 · 0건 20/40, 낱말 OR R@5 0.62 · 0건 4/40. 이 SQL 그대로 다시 잰 값도 같다
     * ({@code evaluate_postgres.py} 「낱말 OR (구현)」). 한 글자 낱말을 버리면 0.57 · 0건 10/40 으로
     * 나빠지고, 맞은 낱말 수로 먼저 정렬해도 달라지지 않아 둘 다 넣지 않았다.
     *
     * <p>{@code patterns} 는 {@link #likePatterns} 가 만든 {@code %낱말%} 들을
     * {@link #PATTERN_SEPARATOR} 로 이은 문자열이다. 배열 바인딩 대신 문자열 하나로 넘겨
     * {@code string_to_array} 로 푼다 — JDBC 배열 타입 처리에 기대지 않는다. 낱말은 글자·숫자뿐이라
     * LIKE 메타문자가 없다.
     */
    @Query(value = """
            select * from wiki_search_chunk
            where scope_key = :scopeKey
              and content like any (string_to_array(:patterns, chr(10)))
            order by bigm_similarity(content, :query) desc, wiki_id asc, chunk_index asc
            limit :limit
            """, nativeQuery = true)
    List<WikiSearchChunk> searchByScopeKey(
            @Param("scopeKey") String scopeKey,
            @Param("patterns") String patterns,
            @Param("query") String query,
            @Param("limit") int limit
    );

    /**
     * 질의를 {@link #searchByScopeKey} 의 {@code patterns} 인자로 바꾼다.
     *
     * <p>NFC 로 맞춘 뒤 글자·숫자가 아닌 문자에서 낱말을 자른다 — {@code "연차(유급)"} 은
     * {@code 연차}·{@code 유급} 이 된다. 중복을 버리고 {@link #MAX_WORDS} 개까지 쓴다. 낱말에는
     * 글자·숫자만 남으므로 LIKE 메타문자({@code \ % _})가 들어갈 수 없다. 낱말이 하나도 없으면
     * 빈 문자열이 되어 0건이다.
     *
     * <p>{@code ai/experiments/corpus-ko/evaluate_postgres.py} 의 {@code production_patterns} 와
     * 같은 규칙이다.
     */
    static String likePatterns(String query) {
        String normalized = java.text.Normalizer.normalize(query, java.text.Normalizer.Form.NFC);
        return java.util.Arrays.stream(normalized.split("[^\\p{L}\\p{N}]+"))
                .filter(word -> !word.isEmpty())
                .distinct()
                .limit(MAX_WORDS)
                .map(word -> "%" + word + "%")
                .collect(java.util.stream.Collectors.joining(PATTERN_SEPARATOR));
    }

    /**
     * 사람이 쓰는 본문 검색의 앞부분입니다. 읽을 수 있는 공간({@code scopeKeys})에서 찾는 말이 든 위키를 {@code pages} 로 모은다.
     *
     * <ul>
     *   <li>{@code hits}: 청크 찾기. {@code like any(patterns)} 라 {@code ft_wiki_search_content}(pg_bigm) 인덱스를 탄다.
     *       pg_bigm 의 LIKE 는 대소문자를 가리므로 영문은 호출하는 쪽이 대소문자 꼴을 패턴에 함께 넣는다.
     *       인덱스로 고른 청크에서 위키 맨 앞 YAML 머리말({@code ---} 줄 사이의 설명·날짜·태그·분류)을 떼고({@code body})
     *       남은 본문으로 다시 거른다. 머리말에만 든 말로는 찾지 않고 미리보기에도 머리말이 나오지 않는다. 색인은 AI 검색
     *       ({@link #searchByScopeKey})과 함께 쓰므로 그대로 두고, 사람이 쓰는 이 검색에서만 뗀다. 머리말은 첫 청크
     *       맨 앞에만 있다(다른 청크는 제목 줄로 시작한다).</li>
     *   <li>{@code words}: 소문자로 바꾼 찾는 말. 찾은 청크 안에서만 몇 개가 들었는지 센다(순위용).</li>
     *   <li>{@code best}: 위키마다 찾는 말이 가장 많이 든 청크 하나. 결과의 미리보기가 된다.</li>
     *   <li>{@code pages}: 본문이나 제목에 찾는 말이 든 위키. 제목은 위키 행 수만큼만 보므로 인덱스 없이 본다.</li>
     * </ul>
     *
     * <p>찾는 말은 글자·숫자뿐이라({@code WikiSearchService}) LIKE 메타문자가 들어오지 않는다.
     */
    String BODY_SEARCH_PAGES = """
            with words as (
                select distinct word from unnest(string_to_array(:words, ' ')) as word
            ),
            hits as (
                select c.wiki_id, c.chunk_index, c.breadcrumb, c.body as content,
                       (select count(*) from words where lower(c.body) like '%' || words.word || '%') as terms,
                       bigm_similarity(c.body, :query) as similarity
                from (
                    select chunk.wiki_id, chunk.chunk_index, chunk.breadcrumb,
                           regexp_replace(chunk.content, '^---\\n.*?\\n---(\\n|$)', '') as body
                    from wiki_search_chunk chunk
                    where chunk.scope_key in (:scopeKeys)
                      and chunk.content like any (string_to_array(:patterns, ' '))
                ) c
                where c.body like any (string_to_array(:patterns, ' '))
            ),
            best as (
                select distinct on (h.wiki_id) h.wiki_id, h.breadcrumb, h.content, h.similarity
                from hits h
                order by h.wiki_id, h.terms desc, h.similarity desc, h.chunk_index
            ),
            pages as (
                select w.wiki_id, w.updated_at,
                       (select count(*) from words
                        where lower(w.title) like '%' || words.word || '%'
                           or exists (select 1 from hits h
                                      where h.wiki_id = w.wiki_id
                                        and lower(h.content) like '%' || words.word || '%')) as terms,
                       (select count(*) from words where lower(w.title) like '%' || words.word || '%') as title_terms
                from wiki w
                where w.scope_key in (:scopeKeys)
                  and (w.wiki_id in (select h.wiki_id from hits h)
                       or exists (select 1 from words where lower(w.title) like '%' || words.word || '%'))
            )
            """;

    /**
     * 읽을 수 있는 공간의 위키를 본문·제목으로 찾아 쪽으로 나눠 줍니다.
     *
     * <p>순위: 찾는 말이 더 많이 든 위키 → 제목에 든 말이 많은 위키 → 미리보기 청크가 질의와 더 닮은 위키 →
     * 최근에 고친 위키. 제목에만 맞은 위키는 {@code breadcrumb}·{@code content} 가 비어 있다.
     */
    @Query(value = BODY_SEARCH_PAGES + """
            select p.wiki_id as "wikiId", b.breadcrumb as "breadcrumb", b.content as "content"
            from pages p
            left join best b on b.wiki_id = p.wiki_id
            order by p.terms desc, p.title_terms desc, coalesce(b.similarity, 0) desc, p.updated_at desc, p.wiki_id
            """,
            countQuery = BODY_SEARCH_PAGES + "select count(*) from pages",
            nativeQuery = true)
    Page<BodyHit> searchBody(
            @Param("scopeKeys") Collection<String> scopeKeys,
            @Param("patterns") String patterns,
            @Param("words") String words,
            @Param("query") String query,
            Pageable pageable
    );

    /** 본문 검색 한 줄: 위키와 그 위키에서 가장 잘 맞은 청크. */
    interface BodyHit {
        Long getWikiId();

        String getBreadcrumb();

        String getContent();
    }
}
