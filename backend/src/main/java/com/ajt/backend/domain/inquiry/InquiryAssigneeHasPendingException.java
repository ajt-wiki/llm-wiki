package com.ajt.backend.domain.inquiry;

import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import com.ajt.backend.global.error.PendingAssigneeResponse;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 답하지 않은 문의를 맡은 사람이 더는 문의를 맡을 수 없게 되어 막았습니다(구판 DR-027).
 *
 * <p>막힌 사람을 모두 응답에 싣는다. 화면은 이 사람들의 문의를 넘긴 뒤 같은 일을 다시 한다.
 */
public class InquiryAssigneeHasPendingException extends BusinessException {

    private final List<PendingAssigneeResponse> pendingAssignees;

    public InquiryAssigneeHasPendingException(List<PendingAssigneeResponse> pendingAssignees) {
        super(ErrorCode.INQUIRY_ASSIGNEE_HAS_PENDING, messageFor(pendingAssignees));
        this.pendingAssignees = List.copyOf(pendingAssignees);
    }

    public List<PendingAssigneeResponse> pendingAssignees() {
        return pendingAssignees;
    }

    private static String messageFor(List<PendingAssigneeResponse> assignees) {
        String who = assignees.size() == 1
                ? "%s 님이 맡아 아직 답하지 않은 문의가 %d건 있습니다."
                        .formatted(assignees.getFirst().name(), assignees.getFirst().pendingCount())
                : assignees.stream()
                        .map(assignee -> "%s 님 %d건".formatted(assignee.name(), assignee.pendingCount()))
                        .collect(Collectors.joining(", ", "맡아 아직 답하지 않은 문의가 있습니다(", ")."));
        return who + " 본인이나 최고관리자가 「담당 문의」에서 다른 담당자에게 넘긴 뒤 다시 해 주세요.";
    }
}
