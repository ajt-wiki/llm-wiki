package com.ajt.backend.domain.document.api;

import com.ajt.backend.domain.document.service.DocumentReviewService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 구성원이 올린 자료의 승인과 반려입니다. */
@RestController
@RequestMapping("/api/v1/documents/{documentId}")
public class DocumentReviewController {

    private final DocumentReviewService reviewService;

    public DocumentReviewController(DocumentReviewService reviewService) {
        this.reviewService = reviewService;
    }

    @PostMapping("/approve")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public DocumentReviewResponse approve(
            @PathVariable long documentId, @Valid @RequestBody DocumentApproveRequest request
    ) {
        return reviewService.approve(documentId, request.contentHash());
    }

    @PostMapping("/reject")
    public DocumentReviewResponse reject(
            @PathVariable long documentId, @Valid @RequestBody DocumentRejectRequest request
    ) {
        return reviewService.reject(documentId, request.reason());
    }
}
