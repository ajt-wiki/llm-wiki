package com.ajt.backend.domain.document.api;

import com.ajt.backend.domain.document.service.DocumentVersionService;
import com.ajt.backend.domain.document.service.VersionRetentionService;
import com.ajt.backend.global.auth.AuthenticatedMember;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 옛 버전의 파일을 몇 개까지 남길지 정합니다. 회사 공통 설정과 자료별 예외가 있다. */
@RestController
public class VersionRetentionController {

    private final VersionRetentionService retentionService;
    private final DocumentVersionService versionService;

    public VersionRetentionController(
            VersionRetentionService retentionService, DocumentVersionService versionService
    ) {
        this.retentionService = retentionService;
        this.versionService = versionService;
    }

    @GetMapping("/api/v1/version-retention")
    public VersionRetentionResponse retention(@AuthenticationPrincipal AuthenticatedMember loginMember) {
        return retentionService.find(loginMember);
    }

    @GetMapping("/api/v1/version-retention/preview")
    public VersionFilesSummary preview(
            @AuthenticationPrincipal AuthenticatedMember loginMember, @RequestParam("keepCount") int keepCount
    ) {
        return retentionService.preview(loginMember, keepCount);
    }

    @PutMapping("/api/v1/version-retention")
    public VersionRetentionResponse change(
            @AuthenticationPrincipal AuthenticatedMember loginMember, @RequestBody VersionRetentionRequest request
    ) {
        return retentionService.change(loginMember, request.keepCount());
    }

    @PutMapping("/api/v1/documents/{documentId}/version-retention")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changeKeepAll(@PathVariable long documentId, @Valid @RequestBody KeepAllVersionsRequest request) {
        versionService.changeKeepAll(documentId, request.keepAll());
    }
}
