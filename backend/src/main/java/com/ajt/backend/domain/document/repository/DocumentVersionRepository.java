package com.ajt.backend.domain.document.repository;

import com.ajt.backend.domain.document.api.VersionFilesSummary;
import com.ajt.backend.domain.document.model.DocumentVersion;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DocumentVersionRepository extends JpaRepository<DocumentVersion, Long> {

    /**
     * 보관 설정에 따라 지울 파일입니다. 미리보기와 정리가 같은 조건을 쓰게 여기에만 적는다.
     *
     * <p>자료마다 파일이 남아 있는 옛 버전을 최근 것부터 세어 {@code keepCount} 를 넘고, 바뀐 지 오래된 것만 고른다.
     */
    String EXPIRED = """
             from (
                select v.id as id, v.documentId as documentId, v.fileSize as fileSize, v.replacedAt as replacedAt,
                       row_number() over (partition by v.documentId order by v.versionNo desc) as newestFirst
                from DocumentVersion v join Document d on d.id = v.documentId
                where v.fileRemovedAt is null and d.keepAllVersions = false
            ) expired
            where expired.newestFirst > :keepCount and expired.replacedAt < :replacedBefore
            """;

    List<DocumentVersion> findAllByDocumentIdOrderByVersionNoAsc(long documentId);

    Optional<DocumentVersion> findByDocumentIdAndVersionNo(long documentId, int versionNo);

    @Query("select new com.ajt.backend.domain.document.api.VersionFilesSummary(count(v), coalesce(sum(v.fileSize), 0))"
            + " from DocumentVersion v where v.fileRemovedAt is null")
    VersionFilesSummary summarizeStoredFiles();

    @Query("select new com.ajt.backend.domain.document.api.VersionFilesSummary("
            + "count(expired.id), coalesce(sum(expired.fileSize), 0))" + EXPIRED)
    VersionFilesSummary summarizeExpiredFiles(
            @Param("keepCount") long keepCount, @Param("replacedBefore") Instant replacedBefore);

    @Query("select distinct expired.documentId" + EXPIRED + " order by expired.documentId")
    List<Long> findDocumentIdsWithExpiredFiles(
            @Param("keepCount") long keepCount, @Param("replacedBefore") Instant replacedBefore);

    @Query("select expired.id" + EXPIRED + " and expired.documentId = :documentId")
    List<Long> findExpiredIds(
            @Param("documentId") long documentId,
            @Param("keepCount") long keepCount,
            @Param("replacedBefore") Instant replacedBefore);

    boolean existsByOriginalPathOrParsedPath(String originalPath, String parsedPath);

    /** 이 버전의 파일을 보관 설정으로 지웠는지 DB 에서 바로 읽습니다. 이미 읽어 둔 버전 행과 상관없이 지금 값을 본다. */
    @Query("select case when count(v) > 0 then true else false end from DocumentVersion v"
            + " where v.documentId = :documentId and v.versionNo = :versionNo and v.fileRemovedAt is not null")
    boolean isFileRemoved(@Param("documentId") long documentId, @Param("versionNo") int versionNo);

    /** 파일이 남아 있는 옛 버전이 이 경로를 쓰는지 봅니다. 보관 설정으로 파일을 지운 버전은 행만 남아 경로를 쓰지 않는다. */
    @Query("select case when count(v) > 0 then true else false end from DocumentVersion v"
            + " where v.fileRemovedAt is null and (v.originalPath = :path or v.parsedPath = :path)")
    boolean existsWithFile(@Param("path") String path);

    @Query("select v from DocumentVersion v where v.documentId in (select d.id from Document d where d.scopeKey = :scopeKey)")
    List<DocumentVersion> findAllInScope(@Param("scopeKey") String scopeKey);

    /** 공간을 통째로 지울 때 씁니다. 문서보다 먼저 지워야 한다. */
    @Modifying
    @Query("delete from DocumentVersion v where v.documentId in (select d.id from Document d where d.scopeKey = :scopeKey)")
    void deleteAllInScope(@Param("scopeKey") String scopeKey);
}
