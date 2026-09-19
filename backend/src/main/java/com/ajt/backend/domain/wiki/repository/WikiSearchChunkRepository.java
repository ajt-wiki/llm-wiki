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

    /**
     * 한국어 2-gram 전문 검색 (PostgreSQL {@code pg_bigm}).
     *
     * <p>{@code ft_wiki_search_content} 이 {@code gin_bigm_ops} GIN 인덱스이고, pg_bigm 이
     * {@code LIKE '%...%'} 를 그 인덱스로 처리한다. MySQL 의
     * {@code match() against (... in boolean mode)} 자리이며, 질의를 통째로 따옴표로 감싸던
     * 구문 검색과 의미가 같다 — 연속 부분문자열 일치다.
     *
     * <p>{@code pattern} 은 호출자가 이스케이프해 만든 {@code %...%} 이고
     * ({@code InternalWikiQueryService.likePattern}), {@code query} 는 순위용 원문이다.
     * 하나로 합치면 순위 계산에 {@code %} 와 이스케이프 문자가 섞인다.
     *
     * <p>2글자 미만 질의는 pg_bigm 이 인덱스를 타지 못하고 순차 스캔이 된다. 결과는 같고
     * 속도만 다르다 (MySQL {@code ngram_token_size=2} 도 1글자를 색인하지 않았다).
     */
    @Query(value = """
            select * from wiki_search_chunk
            where scope_key = :scopeKey
              and content like :pattern escape '\\'
            order by bigm_similarity(content, :query) desc, wiki_id asc, chunk_index asc
            limit :limit
            """, nativeQuery = true)
    List<WikiSearchChunk> searchByScopeKey(
            @Param("scopeKey") String scopeKey,
            @Param("pattern") String pattern,
            @Param("query") String query,
            @Param("limit") int limit
    );
}
