package com.ajt.backend.domain.document.api;

import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.Document;

/** @param jobId 위키 반영 작업. 반려했으면 {@code null} */
public record DocumentReviewResponse(String documentId, String approvalStatus, String rejectionReason, String jobId) {

    public static DocumentReviewResponse of(Document document, AiJob job) {
        return new DocumentReviewResponse(
                String.valueOf(document.id()),
                document.approval().name().toLowerCase(),
                document.rejectionReason(),
                job == null ? null : String.valueOf(job.id()));
    }
}
