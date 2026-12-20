package com.ajt.backend.domain.notice;

import com.ajt.backend.domain.notice.dto.NoticeResponse;
import com.ajt.backend.global.auth.AuthenticatedMember;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class NoticeController {

    private final NoticeService noticeService;

    public NoticeController(NoticeService noticeService) {
        this.noticeService = noticeService;
    }

    /** GET /api/v1/me/notices — 메뉴에 띄울 새 답변·새 반려·들어가기 요청 수. */
    @GetMapping("/api/v1/me/notices")
    public NoticeResponse find(@AuthenticationPrincipal AuthenticatedMember loginMember) {
        return noticeService.find(loginMember);
    }

    /** POST /api/v1/me/notices/join-requests/read — 「공간 찾기」를 열었을 때 들어가기 요청 결과 알림을 지운다. */
    @PostMapping("/api/v1/me/notices/join-requests/read")
    public ResponseEntity<Void> markJoinRequestResultsSeen(@AuthenticationPrincipal AuthenticatedMember loginMember) {
        noticeService.markJoinRequestResultsSeen(loginMember);
        return ResponseEntity.noContent().build();
    }

    /** POST /api/v1/me/notices/rejections/read — 「내 자료」를 열었을 때 반려 알림을 지운다. */
    @PostMapping("/api/v1/me/notices/rejections/read")
    public ResponseEntity<Void> markRejectionsSeen(@AuthenticationPrincipal AuthenticatedMember loginMember) {
        noticeService.markRejectionsSeen(loginMember);
        return ResponseEntity.noContent().build();
    }
}
