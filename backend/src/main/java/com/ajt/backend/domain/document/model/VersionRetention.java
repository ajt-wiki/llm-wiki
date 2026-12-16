package com.ajt.backend.domain.document.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** 옛 버전의 파일을 자료마다 몇 개까지 남길지입니다. 회사에 하나뿐이라 한 행만 둔다. 행이 없으면 모두 남긴다. */
@Entity
@Table(name = "version_retention")
public class VersionRetention {

    public static final short ONLY_ID = 1;

    @Id
    @Column(name = "setting_id")
    private short id = ONLY_ID;

    /** 비어 있으면 모두 남깁니다. */
    @Column(name = "keep_count")
    private Integer keepCount;

    @Column(name = "updated_by", nullable = false)
    private long updatedBy;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public VersionRetention() {
    }

    public void change(Integer keepCount, long updatedBy) {
        this.keepCount = keepCount;
        this.updatedBy = updatedBy;
        this.updatedAt = Instant.now();
    }

    public Integer keepCount() {
        return keepCount;
    }

    public long updatedBy() {
        return updatedBy;
    }

    public Instant updatedAt() {
        return updatedAt;
    }
}
