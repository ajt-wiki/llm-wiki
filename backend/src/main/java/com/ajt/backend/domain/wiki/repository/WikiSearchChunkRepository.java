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

    /**
     * 한국어 2-gram 전문 검색 (PostgreSQL {@code pg_bigm}).
     *
     * <p>{@code ft_wiki_search_content} 이 {@code gin_bigm_ops} GIN 인덱스이고, pg_bigm 이
     * {@code LIKE '%...%'} 를 그 인덱스로 처리한다. {@code patterns} 는 어절마다 만든
     * {@code %어절%} 을 공백으로 이은 것이고({@code InternalWikiQueryService.wordLikePatterns}),
     * {@code string_to_array} 로 되갈라 <b>하나라도 맞는</b> 청크를 낸다. MySQL 시절
     * S15P11B106-261 이후의 {@code match() against (어절들 in boolean mode)} 자리다.
     * 빈 문자열이면 빈 배열이 되어 아무것도 맞지 않는다.
     *
     * <p>{@code LIKE ANY} 에는 {@code ESCAPE} 절을 붙일 수 없지만 PostgreSQL LIKE 의 기본
     * 이스케이프 문자가 역슬래시라 {@code \%}·{@code \_} 는 그대로 글자 하나로 읽힌다.
     *
     * <p>{@code query} 는 순위용 원문이다. 패턴과 합치면 순위 계산에 {@code %} 가 섞인다.
     *
     * <p>2글자 미만 어절은 pg_bigm 이 인덱스를 타지 못하고 순차 스캔이 된다. 결과는 같고
     * 속도만 다르다 (MySQL {@code ngram_token_size=2} 도 1글자를 색인하지 않았다).
     */
    @Query(value = """
            select * from wiki_search_chunk
            where scope_key = :scopeKey
              and content like any (string_to_array(:patterns, ' '))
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
