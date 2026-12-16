package com.ajt.backend.domain.document.repository;

import com.ajt.backend.domain.document.model.Document;
import jakarta.persistence.LockModeType;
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

    boolean existsByDocumentCategoryId(long documentCategoryId);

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

    void deleteAllByScopeKey(String scopeKey);
}
