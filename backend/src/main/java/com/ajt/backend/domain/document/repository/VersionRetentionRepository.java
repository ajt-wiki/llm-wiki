package com.ajt.backend.domain.document.repository;

import com.ajt.backend.domain.document.model.VersionRetention;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface VersionRetentionRepository extends JpaRepository<VersionRetention, Short> {

    @Query("select r from VersionRetention r")
    Optional<VersionRetention> find();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from VersionRetention r")
    Optional<VersionRetention> findForUpdate();

    /** 이 설정으로 지우는 동안 설정이 바뀌지 않게 합니다. 지우는 쪽끼리는 서로 기다리지 않는다. */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select r from VersionRetention r")
    Optional<VersionRetention> findForShare();
}
