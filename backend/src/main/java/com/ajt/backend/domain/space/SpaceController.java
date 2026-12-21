package com.ajt.backend.domain.space;

import com.ajt.backend.domain.space.dto.SpaceListResponse;
import com.ajt.backend.domain.space.dto.SpaceMemberListResponse;
import com.ajt.backend.domain.space.dto.SpaceMemberResponse;
import com.ajt.backend.domain.space.dto.SpaceNameRequest;
import com.ajt.backend.domain.space.dto.SpaceResponse;
import com.ajt.backend.domain.space.dto.SpaceRoleRequest;
import com.ajt.backend.domain.space.dto.SpaceVisibilityRequest;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 공간과 구성원을 관리합니다. */
@RestController
@RequestMapping("/api/v1/spaces")
public class SpaceController {

    private final SpaceService spaceService;

    public SpaceController(SpaceService spaceService) {
        this.spaceService = spaceService;
    }

    @GetMapping
    public SpaceListResponse spaces(@AuthenticationPrincipal AuthenticatedMember loginMember) {
        return spaceService.findSpaces(loginMember);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public SpaceResponse create(
            @AuthenticationPrincipal AuthenticatedMember loginMember,
            @Valid @RequestBody SpaceNameRequest request
    ) {
        return spaceService.create(loginMember, request.name());
    }

    @PatchMapping("/{scopeKey}")
    public SpaceResponse rename(
            @AuthenticationPrincipal AuthenticatedMember loginMember,
            @PathVariable String scopeKey,
            @Valid @RequestBody SpaceNameRequest request
    ) {
        return spaceService.rename(loginMember, scopeKey, request.name());
    }

    /** 들어가 있지 않은 직원의 「공간 찾기」에서 숨기거나 다시 보이게 한다. */
    @PutMapping("/{scopeKey}/visibility")
    public SpaceResponse changeVisibility(
            @AuthenticationPrincipal AuthenticatedMember loginMember,
            @PathVariable String scopeKey,
            @Valid @RequestBody SpaceVisibilityRequest request
    ) {
        return spaceService.changeVisibility(loginMember, scopeKey, request.hidden());
    }

    @DeleteMapping("/{scopeKey}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @AuthenticationPrincipal AuthenticatedMember loginMember,
            @PathVariable String scopeKey
    ) {
        spaceService.delete(loginMember, scopeKey);
    }

    @GetMapping("/{scopeKey}/members")
    public SpaceMemberListResponse members(
            @AuthenticationPrincipal AuthenticatedMember loginMember,
            @PathVariable String scopeKey
    ) {
        return spaceService.findMembers(loginMember, scopeKey);
    }

    @PutMapping("/{scopeKey}/members/{userId}")
    public SpaceMemberResponse putMember(
            @AuthenticationPrincipal AuthenticatedMember loginMember,
            @PathVariable String scopeKey,
            @PathVariable long userId,
            @Valid @RequestBody SpaceRoleRequest request
    ) {
        try {
            return spaceService.putMember(
                    loginMember, scopeKey, userId, SpaceRole.fromApiValue(request.role()));
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, exception.getMessage());
        }
    }

    @DeleteMapping("/{scopeKey}/members/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeMember(
            @AuthenticationPrincipal AuthenticatedMember loginMember,
            @PathVariable String scopeKey,
            @PathVariable long userId
    ) {
        spaceService.removeMember(loginMember, scopeKey, userId);
    }
}
