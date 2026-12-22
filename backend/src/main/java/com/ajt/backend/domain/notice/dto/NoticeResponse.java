package com.ajt.backend.domain.notice.dto;

/**
 * 메뉴에 띄울 알림 수입니다.
 *
 * @param unreadAnswerCount       내가 보낸 문의에 온 답 중 아직 열어 보지 않은 것
 * @param newRejectionCount       내가 올린 자료 중 「내 자료」를 본 뒤로 반려된 것
 * @param pendingJoinRequestCount 내가 승인할 수 있는, 기다리는 들어가기 요청. 최고관리자는 모든 공간의 것을 센다
 * @param joinRequestResultCount  내 들어가기 요청 중 「공간 찾기」를 본 뒤로 승인·거절된 것
 */
public record NoticeResponse(
        long unreadAnswerCount,
        long newRejectionCount,
        long pendingJoinRequestCount,
        long joinRequestResultCount
) {
}
