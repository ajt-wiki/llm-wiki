package com.ajt.backend.domain.wiki.repository;

import com.ajt.backend.domain.wiki.model.WikiChatMessage;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Wiki 관리자 대화를 DB에서 찾는 저장소입니다.
 *
 * <p>대화는 위키(wiki_id) 단위로 저장되지만(FR-AI-004), 조회는 같은 scope(부서)의 위키를
 * 넘나들며 이어져야 한다(S15P11B106-220) — 그래서 단일 wikiId가 아니라 같은 scope에 속한
 * 위키 전체의 대화를 읽는다. 오래 쓴 공간은 대화가 끝없이 쌓이므로 언제나 쪽으로 나눠 읽는다.
 * 순서는 {@code pageable} 이 정한다.
 */
public interface WikiChatMessageRepository extends JpaRepository<WikiChatMessage, Long> {

    @Query("""
            select m from WikiChatMessage m
            where m.wikiId in (select w.id from Wiki w where w.scopeKey = :scopeKey)
            """)
    Page<WikiChatMessage> findConversation(@Param("scopeKey") String scopeKey, Pageable pageable);

    /** {@link #findConversation} 과 같되 전체 개수를 세지 않는다. AI 에 보낼 최근 대화를 읽는다. */
    @Query("""
            select m from WikiChatMessage m
            where m.wikiId in (select w.id from Wiki w where w.scopeKey = :scopeKey)
            """)
    List<WikiChatMessage> findRecentConversation(@Param("scopeKey") String scopeKey, Pageable pageable);
}
