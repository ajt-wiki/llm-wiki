package com.ajt.backend.domain.document.repository;

import com.ajt.backend.domain.document.model.DocumentVersion;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DocumentVersionRepository extends JpaRepository<DocumentVersion, Long> {

    List<DocumentVersion> findAllByDocumentIdOrderByVersionNoAsc(long documentId);

    Optional<DocumentVersion> findByDocumentIdAndVersionNo(long documentId, int versionNo);

    boolean existsByOriginalPathOrParsedPath(String originalPath, String parsedPath);

    @Query("select v from DocumentVersion v where v.documentId in (select d.id from Document d where d.scopeKey = :scopeKey)")
    List<DocumentVersion> findAllInScope(@Param("scopeKey") String scopeKey);

    /** 공간을 통째로 지울 때 씁니다. 문서보다 먼저 지워야 한다. */
    @Modifying
    @Query("delete from DocumentVersion v where v.documentId in (select d.id from Document d where d.scopeKey = :scopeKey)")
    void deleteAllInScope(@Param("scopeKey") String scopeKey);
}
