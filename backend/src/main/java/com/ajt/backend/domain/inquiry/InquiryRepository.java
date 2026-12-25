package com.ajt.backend.domain.inquiry;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 문의를 조회하는 저장소입니다.
 * 목록은 등록자/담당자 범위와 상태·우선순위·기간 필터를 동적으로 조합하므로
 * JpaSpecificationExecutor를 함께 사용합니다.
 */
public interface InquiryRepository extends JpaRepository<Inquiry, Long>, JpaSpecificationExecutor<Inquiry> {

    /**
     * 특정 담당자에게 배정된 문의 중 아직 처리되지 않은(status) 건이 하나라도 있는지 확인합니다.
     * 사용자 수정에서 담당자를 사원으로 강등하거나 비활성화하기 전에 미처리 문의를 검사할 때 사용합니다(구판 DR-027).
     */
    boolean existsByAssignee_IdAndStatus(Long assigneeId, InquiryStatus status);

    /** 넘기지 않으면 막히는 문의가 몇 건인지 세어, 무엇을 하면 풀리는지 알려 줄 때 씁니다. */
    long countByAssignee_IdAndStatus(Long assigneeId, InquiryStatus status);

    /**
     * 문의를 잠가서 읽습니다. 담당자를 넘기는 동안 같은 문의를 다른 사람이 넘기거나 지우지 못한다.
     * 사람 행을 먼저 잠근 뒤에 부른다(사람 → 문의).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from Inquiry i where i.id = :id")
    Optional<Inquiry> findByIdForUpdate(@Param("id") long id);

    /** 내가 보낸 문의에 온 답 중 아직 열어 보지 않은 것의 수. */
    @Query("select count(i) from Inquiry i where i.author.id = :authorId"
            + " and i.status = com.ajt.backend.domain.inquiry.InquiryStatus.DONE and i.authorReadAt is null")
    long countUnreadAnswers(@Param("authorId") long authorId);

    /**
     * 쓴 사람이 답을 열어 봤다고 적습니다. 이 컬럼만 고쳐 문의의 수정 시각은 그대로 둔다.
     * 같은 트랜잭션에서 다시 읽을 때 옛 값을 보지 않도록 영속성 컨텍스트를 비운다.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Inquiry i set i.authorReadAt = :now where i.id = :id and i.authorReadAt is null")
    int markReadByAuthor(@Param("id") long id, @Param("now") Instant now);
}
