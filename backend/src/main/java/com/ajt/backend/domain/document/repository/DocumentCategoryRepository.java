package com.ajt.backend.domain.document.repository;

import com.ajt.backend.domain.document.model.DocumentCategory;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.JpaRepository;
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
