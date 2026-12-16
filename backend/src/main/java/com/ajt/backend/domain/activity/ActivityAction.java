package com.ajt.backend.domain.activity;

/** 나중에 "누가 왜 바꿨나"를 물을 일만 남깁니다. 보기와 검색은 남기지 않는다. */
public enum ActivityAction {
    SPACE_CREATED,
    SPACE_RENAMED,
    SPACE_DELETED,
    SPACE_MEMBER_ADDED,
    SPACE_MEMBER_ROLE_CHANGED,
    SPACE_MEMBER_REMOVED,
    /** 최고관리자가 스스로 공간에 들어갔습니다. 그때부터 그 공간의 자료를 볼 수 있다. */
    SPACE_ENTERED,
    SIGNUP_APPROVED,
    SIGNUP_REJECTED,
    USER_ROLE_CHANGED,
    USER_STATUS_CHANGED,
    DOCUMENT_APPROVED,
    DOCUMENT_REJECTED,
    DOCUMENT_MERGED,
    DOCUMENT_MOVED,
    DOCUMENT_DELETED;

    /** 자료 이름이 들어 있어, 최고관리자라도 관리하지 않는 공간의 것은 보여 주지 않습니다. */
    boolean revealsDocument() {
        return name().startsWith("DOCUMENT_");
    }
}
