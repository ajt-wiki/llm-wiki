package com.ajt.backend.domain.document.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.Instant;
import org.springframework.data.domain.Persistable;

/** 옛 버전의 파일을 자료마다 몇 개까지 남길지입니다. 회사에 하나뿐이라 한 행만 둔다. 행이 없으면 모두 남긴다. */
@Entity
@Table(name = "version_retention")
public class VersionRetention implements Persistable<Short> {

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

    // 키가 정해져 있어 새 행인지 따로 알려 준다. 그러지 않으면 저장이 조회 뒤 덮어쓰기가 되어, 두 사람이 처음 함께
    // 저장할 때 먼저 저장한 값을 못 본 채 덮어쓴다.
    @Transient
    private boolean isNew = true;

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

    @Override
    public Short getId() {
        return id;
    }

    @Override
    public boolean isNew() {
        return isNew;
    }

    @PostLoad
    @PostPersist
    void markNotNew() {
        this.isNew = false;
    }
}
