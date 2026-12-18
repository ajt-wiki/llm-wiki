package com.ajt.backend.domain.activity;

import com.ajt.backend.global.auth.AuthenticatedMember;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ActivityLogController {

    private final ActivityLogService activityLogService;

    public ActivityLogController(ActivityLogService activityLogService) {
        this.activityLogService = activityLogService;
    }

    @GetMapping("/api/v1/activity-logs")
    public ActivityLogListResponse activityLogs(
            @AuthenticationPrincipal AuthenticatedMember loginMember,
            @RequestParam(name = "page", defaultValue = "1") int page,
            @RequestParam(name = "size", defaultValue = "20") int size,
            @RequestParam(name = "scopeKey", required = false) String scopeKey
    ) {
        return activityLogService.find(loginMember, page, size, scopeKey);
    }
}
