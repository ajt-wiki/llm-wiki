package com.ajt.backend.domain.schedule.api;

import java.time.Instant;

/**
 * SCH 일정 승인 요청입니다. 본문 없이 보내도 됩니다.
 *
 * @param expectedUpdatedAt 승인하는 사람이 마지막으로 본 일정의 {@code updatedAt}. 보내면 그 뒤에 내용이 바뀐 일정을
 *                          승인하지 않고 409 로 거절한다
 */
public record ScheduleApproveRequest(Instant expectedUpdatedAt) {
}
