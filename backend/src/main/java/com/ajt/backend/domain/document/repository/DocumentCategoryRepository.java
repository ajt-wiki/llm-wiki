package com.ajt.backend.domain.document.repository;

import com.ajt.backend.domain.document.model.DocumentCategory;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 문서 카테고리를 DB에서 찾는 저장소입니다.
 * scopeKey별 목록 조회와 같은 Wiki 공간 안의 이름 중복 확인에 사용합니다.
 */
public interface DocumentCategoryRepository extends JpaRepository<DocumentCategory, Long> {

    List<DocumentCategory> findAllByScopeKeyOrderByNameAsc(String scopeKey);

    List<DocumentCategory> findAllByScopeKeyIn(Collection<String> scopeKeys, Sort sort);

    boolean existsByScopeKeyAndName(String scopeKey, String name);

    Optional<DocumentCategory> findByScopeKeyAndName(String scopeKey, String name);

    boolean existsByScopeKeyAndNameAndIdNot(String scopeKey, String name, Long id);

    void deleteAllByScopeKey(String scopeKey);

    /** 자료를 넣는 동안 카테고리가 지워지지 않게 읽기 잠금으로 잡습니다. 지우는 쪽이 먼저 잡았으면 끝나길 기다린다. */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select c from DocumentCategory c where c.id = :id")
    Optional<DocumentCategory> findByIdForShare(@Param("id") long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from DocumentCategory c where c.id = :id")
    Optional<DocumentCategory> findByIdForUpdate(@Param("id") long id);

    /**
     * 카테고리마다 문서 수입니다. 지울 수 있는지({@code DocumentRepository#existsByDocumentCategoryId})와
     * 같은 기준이라 승인 전·지우는 중인 문서도 센다. 문서가 없는 카테고리는 결과에 없다.
     */
    @Query("""
            select d.documentCategoryId as categoryId, count(d) as documentCount from Document d
            where d.documentCategoryId in :categoryIds
            group by d.documentCategoryId
            """)
    List<DocumentCount> countDocumentsByCategory(@Param("categoryIds") Collection<Long> categoryIds);

    interface DocumentCount {
        Long getCategoryId();

        long getDocumentCount();
    }
}
