package com.ajt.backend.domain.space;

import com.ajt.backend.domain.space.dto.CompanySpaceListResponse;
import com.ajt.backend.domain.space.dto.PendingJoinRequestListResponse;
import com.ajt.backend.domain.space.dto.SpaceJoinRequestCreateRequest;
import com.ajt.backend.domain.space.dto.SpaceJoinRequestResponse;
import com.ajt.backend.global.auth.AuthenticatedMember;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 공간 찾기와 들어가기 요청입니다. */
@RestController
public class SpaceJoinRequestController {

    private final SpaceJoinRequestService joinRequestService;

    public SpaceJoinRequestController(SpaceJoinRequestService joinRequestService) {
        this.joinRequestService = joinRequestService;
    }

    /** GET /api/v1/company-spaces — 공간 찾기. 숨기지 않은 공간의 이름·관리자·인원과 내 상태. */
    @GetMapping("/api/v1/company-spaces")
    public CompanySpaceListResponse companySpaces(@AuthenticationPrincipal AuthenticatedMember loginMember) {
        return joinRequestService.findCompanySpaces(loginMember);
    }

    @PostMapping("/api/v1/spaces/{scopeKey}/join-requests")
    @ResponseStatus(HttpStatus.CREATED)
    public SpaceJoinRequestResponse request(
            @AuthenticationPrincipal AuthenticatedMember loginMember,
            @PathVariable String scopeKey,
            @Valid @RequestBody(required = false) SpaceJoinRequestCreateRequest request
    ) {
        return joinRequestService.request(loginMember, scopeKey, request == null ? null : request.reason());
    }

    @GetMapping("/api/v1/spaces/{scopeKey}/join-requests")
    public PendingJoinRequestListResponse pending(
            @AuthenticationPrincipal AuthenticatedMember loginMember,
            @PathVariable String scopeKey
    ) {
        return joinRequestService.findPending(loginMember, scopeKey);
    }

    @PostMapping("/api/v1/space-join-requests/{requestId}/approve")
    public SpaceJoinRequestResponse approve(
            @AuthenticationPrincipal AuthenticatedMember loginMember,
            @PathVariable long requestId
    ) {
        return joinRequestService.approve(loginMember, requestId);
    }

    @PostMapping("/api/v1/space-join-requests/{requestId}/reject")
    public SpaceJoinRequestResponse reject(
            @AuthenticationPrincipal AuthenticatedMember loginMember,
            @PathVariable long requestId
    ) {
        return joinRequestService.reject(loginMember, requestId);
    }

    /** 요청한 사람이 기다리는 요청을 거둔다. */
    @DeleteMapping("/api/v1/space-join-requests/{requestId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(
            @AuthenticationPrincipal AuthenticatedMember loginMember,
            @PathVariable long requestId
    ) {
        joinRequestService.cancel(loginMember, requestId);
    }
}
