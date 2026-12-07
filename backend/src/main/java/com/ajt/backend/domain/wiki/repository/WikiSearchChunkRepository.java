package com.ajt.backend.domain.wiki.repository;

import com.ajt.backend.domain.wiki.model.WikiSearchChunk;
import java.util.List;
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
}
