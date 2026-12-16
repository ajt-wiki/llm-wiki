package com.ajt.backend.domain.document.repository;

import com.ajt.backend.domain.document.model.Document;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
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

    Optional<Document> findFirstByScopeKeyAndContentHashAndDocumentCategoryIdIsNotNullAndIdNot(
            String scopeKey, String contentHash, long id);

    /** 내용 값을 아직 계산하지 않은 자료입니다. */
    @Query("select d.id from Document d where d.contentHash is null order by d.id")
    List<Long> findIdsWithoutContentHash();

    void deleteAllByScopeKey(String scopeKey);
}
