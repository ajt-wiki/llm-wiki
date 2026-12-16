package com.ajt.backend.domain.document.repository;

import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.model.WikiScopeVisibilityType;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WikiScopeRepository extends JpaRepository<WikiScope, String> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from WikiScope s where s.scopeKey = :scopeKey")
    Optional<WikiScope> findByIdForUpdate(@Param("scopeKey") String scopeKey);

    @Query(value = "select scope_version from wiki_scope where scope_key = :scopeKey for update", nativeQuery = true)
    Optional<Long> findCurrentVersionForUpdate(@Param("scopeKey") String scopeKey);

    List<WikiScope> findByVisibilityType(WikiScopeVisibilityType visibilityType);

    boolean existsByIndexPath(String indexPath);
}
