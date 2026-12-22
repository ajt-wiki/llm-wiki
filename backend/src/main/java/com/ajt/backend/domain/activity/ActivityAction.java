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
    /** 들어가 있지 않은 직원의 「공간 찾기」에서 공간을 숨기거나 다시 보이게 했습니다. */
    SPACE_VISIBILITY_CHANGED,
    /** 직원이 보낸 들어가기 요청을 승인해 구성원으로 넣었습니다. 관리자가 바로 넣은 것({@link #SPACE_MEMBER_ADDED})과 구별한다. */
    SPACE_JOIN_APPROVED,
    /** 직원이 보낸 들어가기 요청을 거절했습니다. */
    SPACE_JOIN_REJECTED,
    SIGNUP_APPROVED,
    SIGNUP_REJECTED,
    USER_ROLE_CHANGED,
    USER_STATUS_CHANGED,
    VERSION_RETENTION_CHANGED,
    DOCUMENT_APPROVED,
    DOCUMENT_REJECTED,
    DOCUMENT_MERGED,
    /** 위키에 반영된 자료를 새 파일로 바꿨습니다. AI 가 위키에 반영을 마쳤을 때 남는다. */
    DOCUMENT_REPLACED,
    /** 위키에 반영된 자료를 지난 버전의 파일로 되돌렸습니다. AI 가 위키에 반영을 마쳤을 때 남는다. */
    DOCUMENT_RESTORED,
    DOCUMENT_MOVED,
    /** 자료를 지웠습니다. 공간에 들어간 자료는 30일 동안 「지운 자료」에 남는다. */
    DOCUMENT_DELETED,
    /** 「지운 자료」에서 자료를 되살렸습니다. */
    DOCUMENT_UNDELETED,
    /** 지운 자료를 지난 버전까지 파일째 지웠습니다. 30일이 지나 저절로 지운 것은 지운 사람의 이름으로 남는다. */
    DOCUMENT_PURGED,
    /** 보관 설정과 관계없이 옛 버전을 모두 남길지 바꿨습니다. */
    DOCUMENT_RETENTION_CHANGED,
    /** 보관 설정에 따라 옛 버전의 파일을 자동으로 지웠습니다. 설정을 정한 사람의 이름으로 남는다. */
    DOCUMENT_VERSIONS_CLEANED,
    /** 문의를 다른 담당자에게 넘겼습니다. 공간에 속하지 않아 최고관리자만 본다. */
    INQUIRY_REASSIGNED;

    /** 자료 이름이 들어 있어, 최고관리자라도 관리하지 않는 공간의 것은 보여 주지 않습니다. */
    boolean revealsDocument() {
        return name().startsWith("DOCUMENT_");
    }
}
