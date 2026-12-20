package com.ajt.backend.global.error;

/**
 * 답하지 않은 문의가 남아 막힌 사람입니다. 이 사람의 문의를 넘기면 막힌 일을 다시 할 수 있다.
 *
 * @param userId       문의를 맡은 사람
 * @param pendingCount 그 사람이 맡아 아직 답하지 않은 문의 수
 */
public record PendingAssigneeResponse(String userId, String name, long pendingCount) {

    public static PendingAssigneeResponse of(long memberId, String name, long pendingCount) {
        return new PendingAssigneeResponse(String.valueOf(memberId), name, pendingCount);
    }
}
