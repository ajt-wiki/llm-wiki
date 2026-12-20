package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.activity.ActivityAction;
import com.ajt.backend.domain.activity.ActivityLogService;
import com.ajt.backend.domain.document.api.DocumentReviewResponse;
import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentApproval;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 구성원이 올린 자료를 공간 관리자가 확인합니다. 승인해야 AI 가 읽고 위키에 반영한다. */
@Service
public class DocumentReviewService {

    private final DocumentManagementService management;
    private final CurrentMemberProvider currentMemberProvider;
    private final ActivityLogService activityLog;

    public DocumentReviewService(
            DocumentManagementService management,
            CurrentMemberProvider currentMemberProvider,
            ActivityLogService activityLog
    ) {
        this.management = management;
        this.currentMemberProvider = currentMemberProvider;
        this.activityLog = activityLog;
    }

    /**
     * 자료를 승인하고 위키 반영을 시작합니다.
     *
     * @param contentHash 관리자가 열어 본 파일의 내용 값. 확인하는 사이 올린 사람이 파일을 바꿨으면 보지 않은
     *                    파일을 승인하게 되므로 거절한다
     */
    @Transactional
    public DocumentReviewResponse approve(long documentId, String contentHash) {
        long reviewerId = currentMemberProvider.currentMember().memberId();
        Document document = findPendingForUpdate(documentId);
        if (!contentHash.equals(document.contentHash())) {
            throw new BusinessException(ErrorCode.DOCUMENT_CHANGED);
        }
        document.approve(reviewerId);
        AiJob job = management.reprocessDocument(reviewerId, document);
        activityLog.record(reviewerId, ActivityAction.DOCUMENT_APPROVED,
                document.scopeKey(), document.originalFileName(), null);
        return DocumentReviewResponse.of(document, job);
    }

    @Transactional
    public DocumentReviewResponse reject(long documentId, String reason) {
        long reviewerId = currentMemberProvider.currentMember().memberId();
        Document document = findPendingForUpdate(documentId);
        document.reject(reviewerId, reason.trim());
        activityLog.record(reviewerId, ActivityAction.DOCUMENT_REJECTED,
                document.scopeKey(), document.originalFileName(), document.rejectionReason());
        return DocumentReviewResponse.of(document, null);
    }

    /**
     * 두 관리자가 동시에 처리해도 먼저 처리한 결과만 남도록 잠근 뒤 상태를 봅니다.
     * 승인 대기 자료는 AI 작업에 들어갈 수 없으므로, 늦은 쪽에는 AI 작업 중이라는 말 대신 이미 처리됐다고 알린다.
     */
    private Document findPendingForUpdate(long documentId) {
        Document document = management.findManageableEvenInProgressForUpdate(documentId);
        if (!document.isClassified() || document.approval() != DocumentApproval.PENDING) {
            throw new BusinessException(ErrorCode.INVALID_DOCUMENT_STATUS, "승인을 기다리는 자료가 아닙니다.");
        }
        return document;
    }
}
