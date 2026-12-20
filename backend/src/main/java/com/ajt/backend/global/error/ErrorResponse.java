package com.ajt.backend.global.error;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;

/**
 * 공통 오류 응답입니다.
 *
 * @param pendingAssignees {@code INQUIRY_ASSIGNEE_HAS_PENDING} 에만 싣는다. 답하지 않은 문의 때문에 막힌 사람을 모두
 *                         담아, 화면이 그 사람들의 문의만 넘기게 한다. 다른 오류에는 이 필드가 없다.
 */
public record ErrorResponse(
        Instant timestamp,
        int status,
        String error,
        String code,
        String message,
        String path,
        List<FieldErrorResponse> fieldErrors,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<PendingAssigneeResponse> pendingAssignees
) {
    public static ErrorResponse of(ErrorCode errorCode, String path) {
        return of(errorCode, errorCode.message(), path, List.of());
    }

    public static ErrorResponse of(ErrorCode errorCode, String message, String path) {
        return of(errorCode, message, path, List.of());
    }

    public static ErrorResponse of(
            ErrorCode errorCode,
            String message,
            String path,
            List<FieldErrorResponse> fieldErrors
    ) {
        return new ErrorResponse(
                Instant.now(),
                errorCode.status().value(),
                errorCode.status().getReasonPhrase(),
                errorCode.name(),
                message,
                path,
                fieldErrors,
                null
        );
    }

    public ErrorResponse withPendingAssignees(List<PendingAssigneeResponse> assignees) {
        return new ErrorResponse(timestamp, status, error, code, message, path, fieldErrors, List.copyOf(assignees));
    }
}
