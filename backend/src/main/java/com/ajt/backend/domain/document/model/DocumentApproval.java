package com.ajt.backend.domain.document.model;

/** 올린 자료를 위키에 써도 되는지입니다. {@link DocumentStatus} 는 그 뒤의 AI 처리 상태다. */
public enum DocumentApproval {
    /** 공간 관리자의 확인을 기다립니다. 올린 사람과 공간 관리자만 보고 AI 는 읽지 않는다. */
    PENDING,
    APPROVED,
    /** 이유와 함께 돌려보냈습니다. 올린 사람이 고치면 다시 확인을 기다린다. */
    REJECTED
}
