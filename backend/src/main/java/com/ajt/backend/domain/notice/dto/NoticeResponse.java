package com.ajt.backend.domain.notice.dto;

/**
 * 메뉴에 띄울 알림 수입니다.
 *
 * @param unreadAnswerCount 내가 보낸 문의에 온 답 중 아직 열어 보지 않은 것
 * @param newRejectionCount 내가 올린 자료 중 「내 자료」를 본 뒤로 반려된 것
 */
public record NoticeResponse(long unreadAnswerCount, long newRejectionCount) {
}
