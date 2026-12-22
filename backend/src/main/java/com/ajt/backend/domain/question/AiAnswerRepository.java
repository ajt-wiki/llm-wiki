package com.ajt.backend.domain.question;

import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AiAnswerRepository extends JpaRepository<AiAnswer, Long> {

    // 질문 목록의 답변을 한 번에 조회한다(질문마다 개별 조회하면 N+1이 되므로 배치 조회).
    List<AiAnswer> findByQuestion_IdIn(Collection<Long> questionIds);

    /** 한 대화에서 답을 받은 질문과 그 답입니다. 최근 것부터 {@code limit} 개만 읽는다. */
    @Query("""
            select a from AiAnswer a join fetch a.question q
            where q.member.id = :memberId and q.conversationKey = :conversationKey and q.success = true
            order by q.createdAt desc, q.id desc
            """)
    List<AiAnswer> findRecentInConversation(
            @Param("memberId") long memberId, @Param("conversationKey") String conversationKey, Limit limit);
}
