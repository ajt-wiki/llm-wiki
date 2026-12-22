package com.ajt.backend.domain.space;

import com.ajt.backend.domain.member.MemberRepository;
import java.util.Collections;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 공간을 지우는 동안 그 공간에 새 자료가 들어오지 못하게 막습니다.
 *
 * <p>JPA 의 쓰기 잠금은 PostgreSQL 에서 {@code FOR NO KEY UPDATE} 라서 외래 키 검사
 * ({@code FOR KEY SHARE})와 부딪히지 않는다. 그것으로 잠그면 삭제 도중에 올린 문서가 그대로 들어와
 * 삭제가 외래 키 오류로 끝난다. 그래서 {@code FOR UPDATE} 를 직접 쓴다.
 *
 * <p>순서도 중요하다. 올리기·옮기기·구성원 바꾸기는 사람이나 문서를 먼저 잠근 뒤 외래 키로 공간을 기다린다.
 * 삭제가 공간부터 잠그면 서로를 기다리다 멈추므로 같은 순서로 잠그고 공간을 맨 마지막에 잠근다.
 */
@Component
class SpaceDeletionLock {

    private static final List<String> CONTENT_FIRST = List.of(
            """
            select schedule_id from schedule
            where schedule_id in (select schedule_id from schedule_space where scope_key = ?)
            order by schedule_id for update
            """,
            // 옛 공간에서 빼지 못한 자료도 잠근다. 공간을 지우면 그 표시를 비우느라(ON DELETE SET NULL) 그 자료를 고치는데,
            // 「다시 시도」는 그 자료를 잠근 채 이 공간에 작업을 만든다. 공간부터 잠그면 서로를 기다린다.
            """
            select document_id from document where scope_key = ? or pending_removal_scope_key = ?
            order by document_id for update
            """,
            """
            select document_category_id from document_category where scope_key = ?
            order by document_category_id for update
            """,
            // 승인은 요청한 사람과 요청을 잠근 채 구성원을 넣으며 외래 키로 공간을 기다린다. 공간을 먼저 잠그고
            // 요청을 지우려 하면 서로를 기다리므로 요청도 공간보다 먼저 잠근다.
            """
            select space_join_request_id from space_join_request where scope_key = ?
            order by space_join_request_id for update
            """);

    private final MemberRepository memberRepository;
    private final JdbcTemplate jdbcTemplate;

    SpaceDeletionLock(MemberRepository memberRepository, JdbcTemplate jdbcTemplate) {
        this.memberRepository = memberRepository;
        this.jdbcTemplate = jdbcTemplate;
    }

    /** @return 기다리는 동안 다른 사람이 먼저 지웠으면 {@code false} */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean acquire(String scopeKey) {
        // 사람 행은 지우지 않으므로 약한 잠금이면 된다. 강하게 잠그면 문서를 잠근 채 작업을 만드는 쪽(작업의 요청자가
        // 이 사람을 가리킨다)이 이 잠금을 기다리고, 여기서는 그 문서를 기다려 서로 멈춘다.
        memberRepository.lockManagersOf(scopeKey);
        CONTENT_FIRST.forEach(sql -> jdbcTemplate.queryForList(sql, sameForEach(sql, scopeKey)));
        return !jdbcTemplate.queryForList(
                "select scope_key from wiki_scope where scope_key = ? for update", scopeKey).isEmpty();
    }

    /** 자리표시자마다 같은 공간 키를 넣습니다. */
    private static Object[] sameForEach(String sql, String scopeKey) {
        return Collections.nCopies((int) sql.chars().filter(c -> c == '?').count(), scopeKey).toArray();
    }
}
