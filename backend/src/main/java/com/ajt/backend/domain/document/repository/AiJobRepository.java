package com.ajt.backend.domain.document.repository;

import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.AiJobStatus;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

public interface AiJobRepository extends JpaRepository<AiJob, Long> {

    /** 잠긴 행을 기다리지 않고 건너뛰라는 Hibernate 의 약속된 값입니다({@code org.hibernate.Timeouts}). */
    String SKIP_LOCKED = "-2";

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from AiJob j where j.id = :id")
    Optional<AiJob> findByIdForUpdate(@Param("id") long id);

    /**
     * 지금 집을 수 있는 작업을 오래된 순으로 잠급니다.
     *
     * <p>다른 작업자가 집고 있는 행은 기다리지 않고 건너뛴다({@code SKIP LOCKED}). 그래서 작업자가 여럿이어도
     * 서로 줄을 서지 않는다. 대신 공간마다 <b>맨 앞 작업만</b> 후보로 둔다. 그러지 않으면 맨 앞 작업이 잠긴 순간
     * 다른 작업자가 같은 공간의 뒤 작업을 집어, 같은 문서의 교체와 삭제 순서가 뒤바뀔 수 있다.
     *
     * <p>처리 중에 취소한 작업도 작업자가 시작한 문서를 마무리하는 동안(임대가 남아 있는 동안)은 그 공간을 쓰는
     * 중으로 본다. 처리 중 작업만 보면 그사이 다음 작업이 함께 돌아 「공간마다 하나씩」이 깨진다. 작업자가 손을 떼거나
     * 사라진 작업자의 작업을 정리하면 임대가 비워져 다음 작업을 집는다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = SKIP_LOCKED))
    @Query("""
            select j from AiJob j
            where j.status = AiJobStatus.WAITING
              and not exists (
                select 1 from AiJob other
                where other.scopeKey = j.scopeKey
                  and (other.status = AiJobStatus.PROCESSING
                    or (other.status = AiJobStatus.CANCELLED and other.leaseExpiresAt is not null)
                    or (other.status = AiJobStatus.WAITING and other.id < j.id)))
            order by j.id
            """)
    List<AiJob> findClaimableForUpdate(Limit limit);

    /**
     * 작업자가 갱신을 멈춘 작업을 잠급니다. 임대 시각이 아예 없는 처리 중 작업은 이 기능이 생기기 전에 멈춘
     * 작업이다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = SKIP_LOCKED))
    @Query("""
            select j from AiJob j
            where j.leaseExpiresAt < :now
               or (j.status = AiJobStatus.PROCESSING and j.leaseExpiresAt is null)
            order by j.id
            """)
    List<AiJob> findAbandonedForUpdate(@Param("now") Instant now, Limit limit);

    /**
     * DB 의 지금 시각입니다. 임대 시각은 서버마다 다를 수 있는 서버 시계가 아니라 이 시계 하나로 정하고 비교한다.
     *
     * <p>지금 시각을 SQL 안에서 바로 쓰지 않고 읽어 와 다시 넘기는 이유: 임대 시각 열은 시간대 없이 UTC 로 적는데
     * ({@code hibernate.jdbc.time_zone}), DB 의 지금 시각을 그 열과 SQL 에서 바로 비교하면 접속의 시간대로 바뀌어
     * 어긋난다. 한 번 {@link Instant} 로 받아 다른 시각과 같은 길로 적으면 그럴 일이 없다.
     */
    @Query("select instant")
    Instant databaseNow();

    /** 아직 내가 주인인 작업만 임대를 늘립니다. 놓았거나 다른 작업자가 이어받은 작업은 건드리지 않는다. */
    @Modifying
    @Query("""
            update AiJob j set j.leaseExpiresAt = :until
            where j.id = :id and j.attempt = :attempt and j.leaseExpiresAt is not null
            """)
    int renewLease(@Param("id") long id, @Param("attempt") int attempt, @Param("until") Instant until);

    /**
     * 같은 Wiki 공간에서 아직 끝나지 않은 작업이 있는지 확인합니다.
     * 계약상 문서 변환 중인 공간의 Wiki는 관리자 대화로 수정할 수 없습니다(409).
     */
    boolean existsByScopeKeyAndStatusIn(String scopeKey, Collection<AiJobStatus> statuses);

    /**
     * 이 공간들의 작업 이력을 최신순으로 조회합니다. 관리자 「요약 목록」 화면이 회차별로 묶어 보여줍니다.
     *
     * <p>{@code created_at} 동시 생성으로 순서가 흔들리지 않도록 {@code job_id}를 뒤에 둡니다.
     * 업로드 여러 건이 같은 밀리초에 작업을 만들면 정렬만으로는 페이지 경계에서 같은 항목이
     * 두 번 나오거나 빠질 수 있습니다.
     */
    Page<AiJob> findAllByScopeKeyInOrderByCreatedAtDescIdDesc(Collection<String> scopeKeys, Pageable pageable);

    /**
     * 아직 끝나지 않은 작업들입니다(S15P11B106-284).
     *
     * <p>어떤 문서가 이미 작업에 들어갔는지 판단하는 데 쓴다. 문서 상태만으로는 알 수 없다 —
     * 작업이 시작돼도 워커가 그 문서를 집을 때까지 문서는 UPLOADED 로 남고, 동시 실행 수가
     * 제한돼 그 창이 몇 분씩 된다. {@code document_ids} 는 JSON 이라 SQL 로 찾지 않고
     * 진행 중 작업만 읽어 애플리케이션에서 펼친다(진행 중 작업은 소수다).
     */
    List<AiJob> findAllByStatusIn(Collection<AiJobStatus> statuses);

    /**
     * 한 공간의 최근 작업들입니다(S15P11B106-304). 재처리가 「이 문서를 마지막으로 다룬 작업」을
     * 찾는 데 씁니다 — 그 작업이 무엇을 하려던 것인지({@code document_change_types})를 이어받아야
     * 삭제·교체 실패를 같은 종류로 다시 시도할 수 있습니다.
     *
     * <p>{@code document_ids} 가 JSON 이라 SQL 로 문서를 찾지 않고 최근 몇 건만 읽어 애플리케이션에서
     * 펼칩니다({@link #findAllByStatusIn} 과 같은 방식). 재처리는 방금 실패한 작업을 이어받는 것이라
     * 최근 목록 안에 있습니다.
     */
    List<AiJob> findByScopeKeyOrderByIdDesc(String scopeKey, Pageable pageable);

    List<AiJob> findAllByScopeKey(String scopeKey);

    void deleteAllByScopeKey(String scopeKey);
}
