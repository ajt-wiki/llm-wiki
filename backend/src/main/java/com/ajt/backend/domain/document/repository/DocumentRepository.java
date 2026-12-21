package com.ajt.backend.domain.document.repository;

import com.ajt.backend.domain.document.model.Document;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DocumentRepository extends JpaRepository<Document, Long>, JpaSpecificationExecutor<Document> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from Document d where d.id = :id")
    Optional<Document> findByIdForUpdate(@Param("id") long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from Document d where d.id in :ids order by d.id")
    List<Document> findAllByIdForUpdate(@Param("ids") List<Long> ids);

    /**
     * 지울 문서 행을 잠급니다. 지우는 행이라 공간 삭제({@code SpaceDeletionLock})처럼 {@code FOR UPDATE} 로 잠근다.
     * 이미 지워졌으면 비어 있다.
     */
    @Query(value = "select document_id from document where document_id = :id for update", nativeQuery = true)
    Optional<Long> lockForDeletion(@Param("id") long id);

    /** 올린 사람이 아직 보지 않은 반려 수. 「내 자료」 메뉴에 띄운다. */
    @Query("select count(d) from Document d where d.uploaderId = :uploaderId"
            + " and d.approval = com.ajt.backend.domain.document.model.DocumentApproval.REJECTED"
            + " and d.rejectionSeenAt is null")
    long countUnseenRejections(@Param("uploaderId") long uploaderId);

    /**
     * 올린 사람이 「내 자료」를 봤으니 지금까지의 반려를 본 것으로 적습니다. 이 컬럼만 고쳐 자료의 수정 시각은 그대로 둔다.
     * 같은 트랜잭션에서 다시 읽을 때 옛 값을 보지 않도록 영속성 컨텍스트를 비운다.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Document d set d.rejectionSeenAt = :now where d.uploaderId = :uploaderId"
            + " and d.approval = com.ajt.backend.domain.document.model.DocumentApproval.REJECTED"
            + " and d.rejectionSeenAt is null")
    int markRejectionsSeen(@Param("uploaderId") long uploaderId, @Param("now") Instant now);

    /** 공간에서 관리자의 승인을 기다리는 자료 수. 분류 전 자료는 아직 공간에 들어가지 않았다. */
    @Query("select count(d) from Document d where d.scopeKey = :scopeKey"
            + " and d.approval = com.ajt.backend.domain.document.model.DocumentApproval.PENDING"
            + " and d.documentCategoryId is not null and d.deletedAt is null")
    long countAwaitingApproval(@Param("scopeKey") String scopeKey);

    boolean existsByDocumentCategoryId(long documentCategoryId);

    boolean existsByDocumentCategoryIdAndDeletedAtIsNull(long documentCategoryId);

    /** 이 공간들에서 지운 자료입니다. 최근에 지운 것이 먼저다. */
    @Query("""
            select d from Document d
            where d.deletedAt is not null and d.scopeKey in :scopeKeys
            order by d.deletedAt desc, d.id desc
            """)
    List<Document> findDeletedIn(@Param("scopeKeys") Collection<String> scopeKeys);

    /** 이때보다 먼저 지운 자료입니다. */
    @Query("select d.id from Document d where d.deletedAt < :deletedBefore order by d.id")
    List<Long> findIdsDeletedBefore(@Param("deletedBefore") Instant deletedBefore);

    /** 이때보다 먼저 올리고 그 뒤 파일도 바꾸지 않았으며 아직 공간을 정하지 않은 자료입니다. */
    @Query("select d.id from Document d where d.documentCategoryId is null and d.deletedAt is null"
            + " and d.createdAt < :touchedBefore and d.updatedAt < :touchedBefore order by d.id")
    List<Long> findIdsUnclassifiedBefore(@Param("touchedBefore") Instant touchedBefore);

    boolean existsByOriginalPathOrParsedPath(String originalPath, String parsedPath);

    List<Document> findByScopeKey(String scopeKey);

    /** 분류가 끝난 자료만 읽습니다. 분류 전 자료는 임시 공간에 있을 뿐이다. */
    List<Document> findByScopeKeyAndDocumentCategoryIdIsNotNull(String scopeKey);

    /** 공간에 내용이 같은 자료가 있는지 찾습니다. 조건은 유니크 인덱스 {@code uk_document_scope_content} 와 같다. */
    @Query("""
            select d from Document d
            where d.scopeKey = :scopeKey and d.contentHash = :contentHash and d.id <> :exceptId
              and d.documentCategoryId is not null
              and d.approval <> com.ajt.backend.domain.document.model.DocumentApproval.REJECTED
              and d.deletedAt is null
            """)
    Optional<Document> findSameContent(
            @Param("scopeKey") String scopeKey,
            @Param("contentHash") String contentHash,
            @Param("exceptId") long exceptId);

    /** 내용 값을 아직 계산하지 않은 자료입니다. */
    @Query("select d.id from Document d where d.contentHash is null order by d.id")
    List<Long> findIdsWithoutContentHash();

    @Modifying(clearAutomatically = true)
    @Query("update Document d set d.keepAllVersions = :keepAll where d.id = :id")
    void changeKeepAllVersions(@Param("id") long id, @Param("keepAll") boolean keepAll);

    /**
     * 옮기기 전 공간의 위키에서 이 자료를 빼지 못했다고 적습니다. 두 공간의 작업이 같은 자료를 들고 있으므로
     * 자료 전체를 저장하지 않고 이 칸만 고친다.
     */
    @Modifying(flushAutomatically = true)
    @Query("""
            update Document d set d.pendingRemovalScopeKey = :scopeKey, d.pendingRemovalMarkdown = :markdown
            where d.id = :id
            """)
    int markRemovalPending(
            @Param("id") long id, @Param("scopeKey") String scopeKey, @Param("markdown") String markdown);

    /** 그 공간에서 빼기를 마쳤으면 적어 둔 것을 지웁니다. 다른 공간이 적혀 있으면 그대로 둔다. */
    @Modifying(flushAutomatically = true)
    @Query("""
            update Document d set d.pendingRemovalScopeKey = null, d.pendingRemovalMarkdown = null
            where d.id = :id and d.pendingRemovalScopeKey = :scopeKey
            """)
    int clearRemovalPending(@Param("id") long id, @Param("scopeKey") String scopeKey);

    /** 공간을 지울 때 그 공간에서 빼지 못했다고 적어 둔 것을 비웁니다. 지울 위키가 함께 없어진다. */
    @Modifying(flushAutomatically = true)
    @Query("""
            update Document d set d.pendingRemovalScopeKey = null, d.pendingRemovalMarkdown = null
            where d.pendingRemovalScopeKey = :scopeKey
            """)
    int forgetRemovalsPendingIn(@Param("scopeKey") String scopeKey);

    void deleteAllByScopeKey(String scopeKey);
}
