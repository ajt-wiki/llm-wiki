package com.ajt.backend.domain.document.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.ajt.backend.domain.activity.ActivityLogService;
import com.ajt.backend.domain.document.api.DocumentDeleteResponse;
import com.ajt.backend.domain.document.api.DocumentDetailResponse;
import com.ajt.backend.domain.document.api.DocumentFileReplaceResponse;
import com.ajt.backend.domain.document.api.DocumentListResponse;
import com.ajt.backend.domain.document.api.DocumentMetadataUpdateRequest;
import com.ajt.backend.domain.document.api.DocumentRetryResponse;
import com.ajt.backend.domain.document.api.DocumentSummaryResponse;
import com.ajt.backend.domain.document.api.DocumentUpdateResponse;
import com.ajt.backend.domain.document.api.DocumentUploadValidationException;
import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentCategory;
import com.ajt.backend.domain.document.model.DocumentStatus;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.DocumentCategoryRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.DocumentVersionRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.document.storage.DocumentFileMutation;
import com.ajt.backend.domain.document.storage.DocumentFileStorage;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.domain.space.TestSpaces;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import com.ajt.backend.global.ai.client.WikiDocumentChangeType;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.io.IOException;
import java.lang.reflect.Field;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@DisplayName("원본문서 관리 서비스")
class DocumentManagementServiceTest {

    private final CurrentMemberProvider currentMemberProvider = mock(CurrentMemberProvider.class);
    private final DocumentRepository documentRepository = mock(DocumentRepository.class);
    private final DocumentCategoryRepository documentCategoryRepository = mock(DocumentCategoryRepository.class);
    private final AiJobRepository aiJobRepository = mock(AiJobRepository.class);
    private final DocumentParseJobLauncher parseJobLauncher = mock(DocumentParseJobLauncher.class);
    private final DocumentFileStorage documentFileStorage = mock(DocumentFileStorage.class);
    private final DocumentFileMutation documentFileMutation = mock(DocumentFileMutation.class);
    private final MemberRepository memberRepository = mock(MemberRepository.class);
    private final WikiScopeRepository wikiScopeRepository = mock(WikiScopeRepository.class);
    private final SpaceAccessPolicy spaceAccessPolicy = superAdminScopePolicy();
    private final WikiRepository wikiRepository = mock(WikiRepository.class);
    private final DocumentVersionRepository versionRepository = mock(DocumentVersionRepository.class);
    private final DocumentManagementService service = new DocumentManagementService(
            currentMemberProvider,
            documentRepository,
            documentCategoryRepository,
            aiJobRepository,
            parseJobLauncher,
            documentFileStorage,
            memberRepository,
            wikiScopeRepository,
            spaceAccessPolicy,
            wikiRepository,
            versionRepository,
            new DocumentDuplicates(documentRepository),
            new DocumentEraser(documentRepository, versionRepository, documentFileStorage,
                    mock(PublicationFileCleanup.class)),
            mock(ActivityLogService.class)
    );

    @org.junit.jupiter.api.BeforeEach
    void stubLockedDocumentLookup() {
        given(documentRepository.findByIdForUpdate(anyLong()))
                .willAnswer(invocation -> documentRepository.findById(invocation.getArgument(0)));
    }

    private static SpaceAccessPolicy superAdminScopePolicy() {
        SpaceAccessPolicy policy = mock(SpaceAccessPolicy.class);
        given(policy.resolve(anyLong())).willReturn(TestSpaces.superAdmin());
        return policy;
    }

    @Test
    @DisplayName("관리자는 문서 상세와 처리 상태를 조회할 수 있다")
    void getDocumentDetail() throws Exception {
        Document document = uploadedDocument();
        assignId(document, 15L);
        assignTime(document, "createdAt", Instant.parse("2026-07-28T05:00:00Z"));
        assignTime(document, "updatedAt", Instant.parse("2026-07-28T05:01:00Z"));
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentCategoryRepository.findById(7L))
                .willReturn(Optional.of(category(7L, "취업규칙")));

        DocumentDetailResponse response = service.getDocument(15L);

        assertThat(response.documentId()).isEqualTo("15");
        assertThat(response.originalFileName()).isEqualTo("rule.md");
        assertThat(response.scopeKey()).isEqualTo("ALL");
        assertThat(response.status()).isEqualTo("uploaded");
        assertThat(response.documentCategoryId()).isEqualTo("7");
        assertThat(response.documentCategoryName()).isEqualTo("취업규칙");
        assertThat(response.downloadUrl()).isEqualTo("/api/v1/documents/15/file");
        assertThat(response.relatedWikis()).isEmpty();
        assertThat(response.uploadedAt()).isEqualTo(Instant.parse("2026-07-28T05:00:00Z"));
    }

    @Test
    @DisplayName("공간 구성원은 보기만 하고, 들어가 있지 않은 사람에게는 문서가 없는 것처럼 보인다")
    void onlySpaceManagerChangesDocument() throws Exception {
        Document document = Document.uploaded(
                10L, 7L, "D2", "rule.md", "wiki/D2/sources/15/original.md", "text/markdown", 1024L).approveOnUpload();
        assignId(document, 15L);
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentCategoryRepository.findById(7L)).willReturn(Optional.of(category(7L, "D2", "사규")));
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(20L));
        MockMultipartFile file = new MockMultipartFile("file", "updated.md", "text/markdown", "# 새 내용".getBytes());
        List<ThrowingCallable> changes = List.of(
                () -> service.delete(15L),
                () -> service.retry(15L),
                () -> service.replaceFile(15L, file),
                () -> service.update(15L, new DocumentMetadataUpdateRequest(7L, "D2")));

        given(spaceAccessPolicy.resolve(20L)).willReturn(TestSpaces.memberOf("D2"));
        assertThat(service.getDocument(15L).documentId()).isEqualTo("15");
        for (ThrowingCallable change : changes) {
            assertThatThrownBy(change).extracting("errorCode").isEqualTo(ErrorCode.FORBIDDEN);
        }

        given(spaceAccessPolicy.resolve(20L)).willReturn(TestSpaces.managerOf("D1"));
        assertThatThrownBy(() -> service.getDocument(15L)).extracting("errorCode").isEqualTo(ErrorCode.NOT_FOUND);
        for (ThrowingCallable change : changes) {
            assertThatThrownBy(change).extracting("errorCode").isEqualTo(ErrorCode.NOT_FOUND);
        }
    }

    @Test
    @DisplayName("들어가 있지 않은 공간으로는 문서를 옮길 수 없고, 그 공간이 있다는 것도 알리지 않는다")
    void cannotMoveDocumentToSpaceNotManaged() throws Exception {
        Document document = Document.uploaded(
                10L, 7L, "D2", "rule.md", "wiki/D2/sources/15/original.md", "text/markdown", 1024L).approveOnUpload();
        assignId(document, 15L);
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(20L));
        given(spaceAccessPolicy.resolve(20L)).willReturn(TestSpaces.managerOf("D2"));

        assertThatThrownBy(() -> service.update(15L, new DocumentMetadataUpdateRequest(7L, "D1")))
                .extracting("errorCode").isEqualTo(ErrorCode.WIKI_SCOPE_NOT_FOUND);
        // 전체 공개는 누구나 보지만 관리하지는 않는다.
        assertThatThrownBy(() -> service.update(15L, new DocumentMetadataUpdateRequest(7L, "ALL")))
                .extracting("errorCode").isEqualTo(ErrorCode.FORBIDDEN);
    }

    @Test
    @DisplayName("관리자는 원본문서 파일을 원래 파일명·타입으로 다운로드할 수 있다")
    void downloadFileForAdmin() throws Exception {
        Document document = uploadedDocument();
        assignId(document, 15L);
        Resource resource = new ByteArrayResource("hello".getBytes());
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentFileStorage.load("wiki/ALL/sources/15/original.md")).willReturn(resource);

        DocumentFileDownload download = service.downloadFile(15L);

        assertThat(download.fileName()).isEqualTo("rule.md");
        assertThat(download.contentType()).isEqualTo("text/markdown");
        assertThat(download.resource()).isSameAs(resource);
    }

    @Test
    @DisplayName("실패한 문서라도 원본 파일이 있으면 다운로드할 수 있다(S15P11B106-247)")
    void downloadFileAllowsFailedDocumentWhenFileSurvives() throws Exception {
        // AI 변환 실패는 원본을 건드리지 않는다. 실패 원인을 보려면 원본을 열어야 하는데
        // S15P11B106-146의 상태 가드가 FAILED 전체를 막아 이것까지 막혔다.
        Document document = uploadedDocument();
        assignId(document, 15L);
        // 변환 실패는 PARSING → PROCESSING 을 거친 뒤에만 성립한다(Document 가 전이를 막는다).
        document.startParsing();
        document.completeParsing("wiki/ALL/sources/15/parsed.md");
        document.failProcessing("에이전트 실행에 실패했습니다");
        Resource resource = new ByteArrayResource("hello".getBytes());
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentFileStorage.load("wiki/ALL/sources/15/original.md")).willReturn(resource);

        DocumentFileDownload download = service.downloadFile(15L);

        assertThat(download.fileName()).isEqualTo("rule.md");
        assertThat(download.resource()).isSameAs(resource);
    }

    @Test
    @DisplayName("파일 교체가 실패해 원본이 없어졌으면 404로 막는다(S15P11B106-247)")
    void downloadFileRejectsReplaceFailureWhenFileGone() throws Exception {
        // 교체 확정(promote) 실패는 최종 경로에 파일이 없다. 상태가 아니라 이 사실로 막는다 —
        // 실패 종류를 구분할 근거가 DB에 없기 때문이다.
        Document document = uploadedDocument();
        assignId(document, 15L);
        document.failReplace("파일 교체 확정(staging→최종 이동) 실패로 문서 처리에 실패했습니다.");
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentFileStorage.load("wiki/ALL/sources/15/original.md"))
                .willReturn(new ByteArrayResource("x".getBytes()) {
                    @Override
                    public boolean isReadable() {
                        return false;
                    }
                });

        assertThatThrownBy(() -> service.downloadFile(15L))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    @DisplayName("실제 파일이 없으면(유실) 다운로드는 404를 반환한다")
    void downloadFileReturnsNotFoundWhenFileMissing() throws Exception {
        Document document = uploadedDocument();
        assignId(document, 15L);
        Resource missing = mock(Resource.class);
        given(missing.isReadable()).willReturn(false);
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentFileStorage.load("wiki/ALL/sources/15/original.md")).willReturn(missing);

        assertThatThrownBy(() -> service.downloadFile(15L))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    @DisplayName("실패 문서는 재시도 시 대기 상태로 되돌리고 새 AI 작업을 생성한다")
    void retryFailedDocument() throws Exception {
        Document document = uploadedDocument();
        assignId(document, 15L);
        document.startParsing();
        document.failParsing("파싱 실패");
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(aiJobRepository.save(any(AiJob.class))).willAnswer(invocation -> {
            AiJob job = invocation.getArgument(0);
            assignId(job, 42L);
            return job;
        });

        DocumentRetryResponse response = service.retry(15L);

        assertThat(response.jobId()).isEqualTo("42");
        assertThat(response.documentId()).isEqualTo("15");
        assertThat(response.status()).isEqualTo("waiting");
        assertThat(document.status().name()).isEqualTo("UPLOADED");
        assertThat(document.failureReason()).isNull();
        verify(parseJobLauncher).launch(any(AiJob.class));
    }

    @Test
    @DisplayName("삭제가 실패한 문서를 재시도하면 다시 걷어내기로 돈다")
    void retryResumesRemovalForFailedDeletion() throws Exception {
        Document document = parsedDocument();
        assignId(document, 15L);
        document.markForDeletion();
        document.failDeleting("걷어내기 실패");
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentFileStorage.readText("wiki/ALL/sources/15/parsed.md")).willReturn("옛 본문");
        given(aiJobRepository.findByScopeKeyOrderByIdDesc(eq("ALL"), any()))
                .willReturn(List.of(removalJob(15L)));
        given(aiJobRepository.save(any(AiJob.class))).willAnswer(invocation -> {
            AiJob job = invocation.getArgument(0);
            assignId(job, 42L);
            return job;
        });

        service.retry(15L);

        // 되돌아갈 자리는 UPLOADED 가 아니라 DELETING 이다 — 걷어내기가 성공해야 행이 지워진다.
        assertThat(document.status()).isEqualTo(DocumentStatus.DELETING);
        ArgumentCaptor<AiJob> jobs = ArgumentCaptor.forClass(AiJob.class);
        verify(parseJobLauncher).launch(jobs.capture());
        assertThat(planOf(jobs.getValue()).changeTypeOf(15L)).isEqualTo(WikiDocumentChangeType.DOCUMENT_REMOVED);
        assertThat(planOf(jobs.getValue()).removedParsedMarkdownOf(15L)).isEqualTo("옛 본문");
    }

    @Test
    @DisplayName("삭제 재시도인데 옛 파싱 본문이 없으면 추가 반영으로 강등하지 않고 막는다")
    void rejectsRemovalRetryWithoutParsedMarkdown() throws Exception {
        // 폴백하면 지우려던 문서를 Wiki 에 도로 넣는다. 그래서 작업을 아예 만들지 않는다.
        Document document = parsedDocument();
        assignId(document, 15L);
        document.markForDeletion();
        document.failDeleting("걷어내기 실패");
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        willThrow(new IOException("파싱 파일 유실"))
                .given(documentFileStorage).readText("wiki/ALL/sources/15/parsed.md");
        given(aiJobRepository.findByScopeKeyOrderByIdDesc(eq("ALL"), any()))
                .willReturn(List.of(removalJob(15L)));

        assertThatThrownBy(() -> service.retry(15L))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.INVALID_DOCUMENT_STATUS);

        assertThat(document.status()).isEqualTo(DocumentStatus.FAILED);
        verify(parseJobLauncher, never()).launch(any(AiJob.class));
        verify(aiJobRepository, never()).save(any(AiJob.class));
    }

    @Test
    @DisplayName("교체가 실패한 문서를 재시도하면 다시 교체로 돈다")
    void retryResumesReplacementForFailedReplace() throws Exception {
        Document document = parsedDocument();
        assignId(document, 15L);
        // 교체는 재처리로 돌다가 Wiki 반영 단계에서 실패한다.
        document.markForReprocess();
        document.startParsing();
        document.completeParsing("wiki/ALL/sources/15/parsed.md", List.of(101L));
        document.failProcessing("교체 반영 실패");
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentFileStorage.readText("wiki/ALL/sources/15/parsed.md")).willReturn("옛 본문");
        given(aiJobRepository.findByScopeKeyOrderByIdDesc(eq("ALL"), any()))
                .willReturn(List.of(jobWithChangeType(15L, WikiDocumentChangeType.DOCUMENT_REPLACED)));
        given(aiJobRepository.save(any(AiJob.class))).willAnswer(invocation -> {
            AiJob job = invocation.getArgument(0);
            assignId(job, 42L);
            return job;
        });

        service.retry(15L);

        ArgumentCaptor<AiJob> jobs = ArgumentCaptor.forClass(AiJob.class);
        verify(parseJobLauncher).launch(jobs.capture());
        assertThat(planOf(jobs.getValue()).changeTypeOf(15L)).isEqualTo(WikiDocumentChangeType.DOCUMENT_REPLACED);
    }

    @Test
    @DisplayName("삭제 작업을 만들 때 무엇을 하려는 작업인지 함께 남긴다")
    void deleteRecordsChangeTypeOnJob() throws Exception {
        Document document = parsedDocument();
        assignId(document, 15L);
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentFileStorage.readText("wiki/ALL/sources/15/parsed.md")).willReturn("옛 본문");
        given(aiJobRepository.save(any(AiJob.class))).willAnswer(invocation -> {
            AiJob job = invocation.getArgument(0);
            assignId(job, 42L);
            return job;
        });

        service.delete(15L);

        ArgumentCaptor<AiJob> saved = ArgumentCaptor.forClass(AiJob.class);
        verify(aiJobRepository).save(saved.capture());
        assertThat(saved.getValue().changeTypeOf(15L))
                .contains(WikiDocumentChangeType.DOCUMENT_REMOVED.value());
    }

    /** 이 문서를 걷어내려던 작업 이력입니다. 재처리가 종류를 이어받는지 볼 때 씁니다. */
    private AiJob removalJob(long documentId) {
        return jobWithChangeType(documentId, WikiDocumentChangeType.DOCUMENT_REMOVED);
    }

    private AiJob jobWithChangeType(long documentId, WikiDocumentChangeType changeType) {
        AiJob job = AiJob.waiting(10L, "ALL", "ALL/jobs/old", List.of(documentId));
        job.recordPlan(java.util.Map.of(String.valueOf(documentId), changeType.value()), null);
        return job;
    }

    @Test
    @DisplayName("실패 또는 취소 상태가 아닌 문서는 재시도할 수 없다")
    void rejectsRetryForNonFailedDocument() throws Exception {
        Document document = uploadedDocument();
        assignId(document, 15L);
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));

        assertThatThrownBy(() -> service.retry(15L))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.INVALID_DOCUMENT_STATUS);
    }

    private static final String CANDIDATE = "wiki/ALL/sources/15/versions/v2/original.md";

    @Test
    @DisplayName("파일 교체 접수 뒤에도 위키 공개 전까지 기존 원본을 계속 제공한다")
    void replaceFileStoresNewFileAndReprocesses() throws Exception {
        Document document = documentReadyForReplacement();
        given(documentFileStorage.storeReplacementOriginal(eq("ALL"), eq(15L), any())).willReturn(CANDIDATE);
        given(aiJobRepository.save(any(AiJob.class))).willAnswer(invocation -> {
            AiJob job = invocation.getArgument(0);
            assignId(job, 42L);
            return job;
        });

        DocumentFileReplaceResponse response = service.replaceFile(15L, replacementUpload());

        assertThat(response.jobId()).isEqualTo("42");
        assertThat(response.status()).isEqualTo("waiting");
        assertThat(document.originalFileName()).isEqualTo("rule.md");
        assertThat(document.originalPath()).isEqualTo("wiki/ALL/sources/15/original.md");
        verify(documentFileStorage).writeText(eq(CANDIDATE + ".properties"), anyString());
        verify(documentFileStorage, never()).delete(anyString());
        verify(parseJobLauncher).launch(org.mockito.ArgumentMatchers.argThat(
                job -> job.workspacePath().equals(CANDIDATE)));
    }

    @Test
    @DisplayName("교체 작업 등록 롤백 시 후보 파일만 정리한다")
    void rollbackDiscardsOnlyReplacementCandidate() throws Exception {
        Document document = documentReadyForReplacement();
        given(documentFileStorage.storeReplacementOriginal(eq("ALL"), eq(15L), any())).willReturn(CANDIDATE);
        given(aiJobRepository.save(any(AiJob.class))).willAnswer(invocation -> {
            AiJob job = invocation.getArgument(0);
            assignId(job, 42L);
            return job;
        });

        TransactionSynchronizationManager.initSynchronization();
        try {
            service.replaceFile(15L, replacementUpload());
            fireAfterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);

            verify(documentFileStorage).delete(CANDIDATE);
            verify(documentFileStorage).delete(CANDIDATE + ".properties");
            verify(documentFileStorage, never()).delete(document.originalPath());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("실패 후 새 교체를 접수하면 커밋 뒤에 이전 후보만 정리한다")
    void newReplacementDiscardsSupersededCandidateAfterCommit() throws Exception {
        Document document = documentReadyForReplacement();
        String superseded = "wiki/ALL/sources/15/versions/discarded/original.md";
        AiJob previous = AiJob.waiting(10L, "ALL", superseded, List.of(15L));
        given(aiJobRepository.findByScopeKeyOrderByIdDesc(eq("ALL"), any())).willReturn(List.of(previous));
        given(documentFileStorage.storeReplacementOriginal(eq("ALL"), eq(15L), any())).willReturn(CANDIDATE);
        given(aiJobRepository.save(any(AiJob.class))).willAnswer(invocation -> {
            AiJob job = invocation.getArgument(0);
            assignId(job, 42L);
            return job;
        });

        TransactionSynchronizationManager.initSynchronization();
        try {
            service.replaceFile(15L, replacementUpload());
            verify(documentFileStorage, never()).delete(anyString());
            fireAfterCommit();

            verify(documentFileStorage).delete(superseded);
            verify(documentFileStorage).delete("wiki/ALL/sources/15/versions/discarded/parsed.md");
            verify(documentFileStorage, never()).delete(document.originalPath());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private Document documentReadyForReplacement() throws Exception {
        Document document = uploadedDocument();
        assignId(document, 15L);
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        return document;
    }

    private MockMultipartFile replacementUpload() {
        return new MockMultipartFile("file", "updated.md", "text/markdown", "# 새 내용".getBytes());
    }

    @Test
    @DisplayName("허용되지 않는 형식의 파일로 교체하면 업로드 검증 오류를 반환한다")
    void rejectsReplaceForInvalidFile() {
        Document document = uploadedDocument();
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));

        assertThatThrownBy(() -> service.replaceFile(15L,
                new MockMultipartFile("file", "bad.exe", "application/octet-stream", "x".getBytes())))
                .isInstanceOf(DocumentUploadValidationException.class);
    }

    @Test
    @DisplayName("처리 중인 문서는 파일을 교체할 수 없다")
    void rejectsReplaceWhenInProgress() throws Exception {
        Document document = uploadedDocument();
        assignId(document, 15L);
        document.startParsing(); // PARSING 상태로 전환
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));

        assertThatThrownBy(() -> service.replaceFile(15L,
                new MockMultipartFile("file", "updated.md", "text/markdown", "# 새 내용".getBytes())))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.errorCode()).isEqualTo(ErrorCode.DOCUMENT_IN_PROGRESS);
                    assertThat(error.getMessage()).isEqualTo(ErrorCode.DOCUMENT_IN_PROGRESS.message());
                });
    }

    @Test
    @DisplayName("목록은 필터·페이지 정보로 조회한다")
    void findDocumentsForAdmin() throws Exception {
        Document document = uploadedDocument();
        assignId(document, 15L);
        assignTime(document, "createdAt", Instant.parse("2026-07-28T05:00:00Z"));
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findAll(any(Specification.class), any(Pageable.class)))
                .willReturn(new PageImpl<>(List.of(document), PageRequest.of(0, 20), 1));
        given(documentCategoryRepository.findAllById(any())).willReturn(List.of(category(7L, "취업규칙")));

        DocumentListResponse response =
                service.findDocuments(1, 20, "ALL", null, "uploaded", null, null, null, null, null, null, null, null);

        assertThat(response.totalCount()).isEqualTo(1);
        assertThat(response.page()).isEqualTo(1);
        assertThat(response.size()).isEqualTo(20);
        assertThat(response.items()).hasSize(1);
        DocumentSummaryResponse item = response.items().get(0);
        assertThat(item.documentId()).isEqualTo("15");
        assertThat(item.originalFileName()).isEqualTo("rule.md");
        assertThat(item.scopeKey()).isEqualTo("ALL");
        assertThat(item.status()).isEqualTo("uploaded");
        assertThat(item.documentCategoryName()).isEqualTo("취업규칙");
    }

    @Test
    @DisplayName("상세는 이 문서를 근거로 삼는 Wiki 를 제목과 함께 준다")
    void detailExposesRelatedWikis() throws Exception {
        // 예전에는 이 목록을 비워 둬서 화면이 언제나 「이 문서로 반영된 위키가 없습니다」였다.
        Document document = uploadedDocument();
        assignId(document, 15L);
        document.startParsing();
        document.completeParsing("wiki/ALL/sources/15/parsed.md", List.of());
        document.completeProcessing(List.of(101L, 102L));
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentCategoryRepository.findById(7L)).willReturn(Optional.of(category(7L, "취업규칙")));
        // 목 생성을 stubbing 안에서 하면 Mockito 가 중첩 stubbing 으로 보고 막는다. 먼저 만든다.
        var firstWiki = wiki(101L, "연차휴가 사용 절차");
        var secondWiki = wiki(102L, "복지 포인트 안내");
        given(wikiRepository.findAllById(List.of(101L, 102L)))
                .willReturn(List.of(firstWiki, secondWiki));

        DocumentDetailResponse response = service.getDocument(15L);

        // 순서는 문서에 저장된 참조 순서를 지킨다.
        assertThat(response.relatedWikis())
                .extracting(DocumentDetailResponse.RelatedWikiResponse::wikiId,
                        DocumentDetailResponse.RelatedWikiResponse::title)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("101", "연차휴가 사용 절차"),
                        org.assertj.core.groups.Tuple.tuple("102", "복지 포인트 안내"));
    }

    @Test
    @DisplayName("지워진 Wiki 를 가리키는 참조는 상세에서 건너뛴다")
    void detailSkipsMissingRelatedWikis() throws Exception {
        Document document = uploadedDocument();
        assignId(document, 15L);
        document.startParsing();
        document.completeParsing("wiki/ALL/sources/15/parsed.md", List.of());
        document.completeProcessing(List.of(101L, 999L));
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentCategoryRepository.findById(7L)).willReturn(Optional.of(category(7L, "취업규칙")));
        var survivingWiki = wiki(101L, "연차휴가 사용 절차");
        given(wikiRepository.findAllById(List.of(101L, 999L))).willReturn(List.of(survivingWiki));

        DocumentDetailResponse response = service.getDocument(15L);

        assertThat(response.relatedWikis()).hasSize(1);
        assertThat(response.relatedWikis().get(0).wikiId()).isEqualTo("101");
    }

    private com.ajt.backend.domain.wiki.model.Wiki wiki(long id, String title) {
        com.ajt.backend.domain.wiki.model.Wiki wiki =
                mock(com.ajt.backend.domain.wiki.model.Wiki.class);
        given(wiki.id()).willReturn(id);
        given(wiki.title()).willReturn(title);
        return wiki;
    }

    @Test
    @DisplayName("목록은 문서가 아직 Wiki 근거인지 알 수 있게 위키 수를 함께 준다")
    void findDocumentsExposesWikiCount() throws Exception {
        // 삭제·교체가 실패한 문서는 status 가 FAILED 여도 Wiki 근거로는 그대로 남아 있다.
        // 목록 화면이 그 둘을 구분하려면 상태만으로는 부족하다(S15P11B106-306).
        Document document = uploadedDocument();
        assignId(document, 15L);
        document.startParsing();
        document.completeParsing("wiki/ALL/sources/15/parsed.md", List.of());
        document.completeProcessing(List.of(101L));
        document.markForDeletion();
        document.failDeleting("걷어내기 실패");
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findAll(any(Specification.class), any(Pageable.class)))
                .willReturn(new PageImpl<>(List.of(document), PageRequest.of(0, 20), 1));
        given(documentCategoryRepository.findAllById(any())).willReturn(List.of(category(7L, "취업규칙")));

        DocumentListResponse response =
                service.findDocuments(1, 20, "ALL", null, "failed", null, null, null, null, null, null, null, null);

        DocumentSummaryResponse item = response.items().get(0);
        assertThat(item.status()).isEqualTo("failed");
        assertThat(item.wikiCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("목록은 관련 위키 이름과 버전, 바뀐 날을 함께 주고 위키는 한 번에 조회한다")
    void findDocumentsExposesRelatedWikisAndVersion() throws Exception {
        Document first = uploadedDocument();
        assignId(first, 15L);
        assignTime(first, "updatedAt", Instant.parse("2026-12-14T05:00:00Z"));
        first.startParsing();
        first.completeParsing("wiki/ALL/sources/15/parsed.md", List.of());
        first.completeProcessing(List.of(101L, 999L));
        Document second = uploadedDocument();
        assignId(second, 16L);
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findAll(any(Specification.class), any(Pageable.class)))
                .willReturn(new PageImpl<>(List.of(first, second), PageRequest.of(0, 20), 2));
        given(documentCategoryRepository.findAllById(any())).willReturn(List.of(category(7L, "취업규칙")));
        var survivingWiki = wiki(101L, "휴가 규정");
        given(wikiRepository.findAllById(Set.of(101L, 999L))).willReturn(List.of(survivingWiki));

        List<DocumentSummaryResponse> items =
                service.findDocuments(1, 20, null, null, null, null, null, null, null, null, null, null, null).items();

        // 지워진 위키를 가리키는 참조는 건너뛴다.
        assertThat(items.get(0).relatedWikis())
                .containsExactly(new DocumentDetailResponse.RelatedWikiResponse("101", "휴가 규정"));
        assertThat(items.get(0).versionNo()).isEqualTo(1);
        assertThat(items.get(0).updatedAt()).isEqualTo(Instant.parse("2026-12-14T05:00:00Z"));
        assertThat(items.get(1).relatedWikis()).isEmpty();
        verify(wikiRepository, times(1)).findAllById(any());
    }

    @Test
    @DisplayName("관리자는 문서 메타데이터를 수정하고 재처리 작업을 생성한다")
    void updatesDocumentMetadata() throws Exception {
        Document document = processedDocument();
        assignId(document, 15L);
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentCategoryRepository.findById(7L)).willReturn(Optional.of(category(7L, "취업규칙")));
        given(aiJobRepository.save(any(AiJob.class))).willAnswer(invocation -> {
            AiJob job = invocation.getArgument(0);
            assignId(job, 42L);
            return job;
        });

        DocumentUpdateResponse response = service.update(
                15L, new DocumentMetadataUpdateRequest(7L, "ALL"));

        assertThat(response.jobId()).isEqualTo("42");
        assertThat(response.status()).isEqualTo("waiting");
        assertThat(response.document().documentId()).isEqualTo("15");
        assertThat(response.document().documentCategoryName()).isEqualTo("취업규칙");
        assertThat(document.status().name()).isEqualTo("UPLOADED");
        verify(parseJobLauncher).launch(any(AiJob.class));
        // 같은 범위 수정은 이 문서만 증분 재처리한다(범위 전체를 훑지 않는다).
        verify(documentRepository, never()).findByScopeKey(any());
    }

    @Test
    @DisplayName("공간이 바뀌면 기존 범위는 걷어내고 새 범위에 이 문서만 반영한다")
    void updatesDocumentMetadataWithScopeChange() throws Exception {
        Document document = parsedDocument(); // scope "ALL", parsedPath 있음
        assignId(document, 15L);
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentCategoryRepository.findById(4L)).willReturn(Optional.of(category(4L, "D1-D3", "사규")));
        given(documentFileStorage.readText("wiki/ALL/sources/15/parsed.md")).willReturn("# 옛 취업규칙\n본문");
        given(documentFileStorage.moveToScope(anyString(), any(), eq("D1-D3"), eq(15L))).willReturn(documentFileMutation);
        given(documentFileMutation.originalPath()).willReturn("wiki/D1-D3/sources/15/original.md");
        given(documentFileMutation.parsedPath()).willReturn("wiki/D1-D3/sources/15/parsed.md");
        given(documentRepository.findByScopeKey("ALL")).willReturn(List.of(document));
        given(documentRepository.findByScopeKey("D1-D3")).willReturn(List.of());
        given(aiJobRepository.save(any(AiJob.class))).willAnswer(invocation -> {
            AiJob job = invocation.getArgument(0);
            assignId(job, 42L);
            return job;
        });

        DocumentUpdateResponse response = service.update(
                15L, new DocumentMetadataUpdateRequest(4L, "D1-D3"));

        assertThat(response.jobId()).isEqualTo("42");
        assertThat(response.document().scopeKey()).isEqualTo("D1-D3");
        assertThat(response.document().documentCategoryName()).isEqualTo("사규");
        assertThat(document.scopeKey()).isEqualTo("D1-D3");
        assertThat(document.status().name()).isEqualTo("UPLOADED");
        assertThat(response.reprocessJobs()).hasSize(2);

        // 기존 범위 걷어내기 + 새 범위 반영 → 재처리 작업 2건. 범위 전체를 다시 훑지 않는다.
        ArgumentCaptor<AiJob> jobs = ArgumentCaptor.forClass(AiJob.class);
        verify(parseJobLauncher, times(2)).launch(jobs.capture());

        AiJob removeJob = jobs.getAllValues().get(0);
        DocumentReprocessPlan removePlan = planOf(jobs.getAllValues().get(0));
        assertThat(removeJob.scopeKey()).isEqualTo("ALL");
        assertThat(removeJob.documentIds()).containsExactly(15L);
        assertThat(removePlan.changeTypeOf(15L)).isEqualTo(WikiDocumentChangeType.DOCUMENT_REMOVED);
        // 파일을 옮기기 전에 읽은 본문이어야 한다 — 이동 뒤 옛 경로에서는 읽을 수 없다.
        assertThat(removePlan.removedParsedMarkdownOf(15L)).isEqualTo("# 옛 취업규칙\n본문");

        AiJob addJob = jobs.getAllValues().get(1);
        assertThat(addJob.scopeKey()).isEqualTo("D1-D3");
        assertThat(addJob.documentIds()).containsExactly(15L);
        assertThat(planOf(jobs.getAllValues().get(1)).changeTypeOf(15L))
                .isEqualTo(WikiDocumentChangeType.DOCUMENT_ADDED);
    }

    @Test
    @DisplayName("공간 변경 시 옛 파싱 본문이 없으면 걷어내기를 건너뛰고 새 범위만 반영한다")
    void skipsRemovalWhenParsedMarkdownIsMissing() throws Exception {
        Document document = processedDocument(); // parsedPath 없음
        assignId(document, 15L);
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentCategoryRepository.findById(4L)).willReturn(Optional.of(category(4L, "D1-D3", "사규")));
        given(documentFileStorage.moveToScope(anyString(), any(), eq("D1-D3"), eq(15L))).willReturn(documentFileMutation);
        given(documentFileMutation.originalPath()).willReturn("wiki/D1-D3/sources/15/original.md");
        given(documentFileMutation.parsedPath()).willReturn(null);
        given(documentRepository.findByScopeKey("ALL")).willReturn(List.of(document));
        given(documentRepository.findByScopeKey("D1-D3")).willReturn(List.of());
        given(aiJobRepository.save(any(AiJob.class))).willAnswer(invocation -> {
            AiJob job = invocation.getArgument(0);
            assignId(job, 42L);
            return job;
        });

        DocumentUpdateResponse response = service.update(
                15L, new DocumentMetadataUpdateRequest(4L, "D1-D3"));

        assertThat(response.reprocessJobs()).hasSize(1);
        assertThat(response.reprocessJobs().get(0).scopeKey()).isEqualTo("D1-D3");

        ArgumentCaptor<AiJob> jobs = ArgumentCaptor.forClass(AiJob.class);
        verify(parseJobLauncher, times(1)).launch(jobs.capture());
        assertThat(planOf(jobs.getValue()).changeTypeOf(15L)).isEqualTo(WikiDocumentChangeType.DOCUMENT_ADDED);
    }

    @Test
    @DisplayName("공간 변경은 새 범위에 처리 중 문서가 있으면 막는다")
    void rejectsScopeChangeWhenNewScopeIsProcessing() throws Exception {
        Document document = processedDocument();
        assignId(document, 15L);
        Document processing = uploadedDocument();
        assignId(processing, 16L);
        processing.startParsing();
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentCategoryRepository.findById(4L)).willReturn(Optional.of(category(4L, "D1-D3", "사규")));
        given(documentRepository.findByScopeKey("ALL")).willReturn(List.of(document));
        given(documentRepository.findByScopeKey("D1-D3")).willReturn(List.of(processing));

        assertThatThrownBy(() -> service.update(
                15L, new DocumentMetadataUpdateRequest(4L, "D1-D3")))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.WIKI_EDIT_IN_PROGRESS);

        verify(documentFileStorage, never()).moveToScope(any(), any(), any(), anyLong());
    }

    @Test
    @DisplayName("공간 이동 뒤 작업 생성이 실패하면 파일 이동을 되돌린다")
    void rollsBackFilesWhenScopeReprocessCreationFails() throws Exception {
        Document document = processedDocument();
        assignId(document, 15L);
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentCategoryRepository.findById(4L)).willReturn(Optional.of(category(4L, "D1-D3", "사규")));
        given(documentRepository.findByScopeKey("ALL")).willReturn(List.of(document), List.of());
        given(documentRepository.findByScopeKey("D1-D3")).willReturn(List.of(), List.of(document));
        given(documentFileStorage.moveToScope(anyString(), any(), eq("D1-D3"), eq(15L))).willReturn(documentFileMutation);
        given(documentFileMutation.originalPath()).willReturn("wiki/D1-D3/sources/15/original.md");
        given(documentFileMutation.parsedPath()).willReturn(null);
        given(aiJobRepository.save(any(AiJob.class))).willThrow(new IllegalStateException("작업 저장 실패"));

        assertThatThrownBy(() -> service.update(
                15L, new DocumentMetadataUpdateRequest(4L, "D1-D3")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("작업 저장 실패");

        verify(documentFileMutation).rollback();
    }

    @Test
    @DisplayName("처리 중인 문서는 수정할 수 없다(409)")
    void rejectsUpdateWhenProcessing() throws Exception {
        Document document = uploadedDocument();
        assignId(document, 15L);
        document.startParsing(); // UPLOADED -> PARSING (처리 중)
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));

        assertThatThrownBy(() -> service.update(15L, new DocumentMetadataUpdateRequest(7L, "ALL")))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.DOCUMENT_IN_PROGRESS);
    }

    @Test
    @DisplayName("관리자는 문서를 삭제하고 이 문서를 근거로 쓴 Wiki를 걷어낸다")
    void deletesDocument() throws Exception {
        Document document = parsedDocument();
        assignId(document, 15L);
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentRepository.findByScopeKey("ALL")).willReturn(List.of(document));
        given(documentFileStorage.readText("wiki/ALL/sources/15/parsed.md")).willReturn("# 취업규칙\n본문");
        given(aiJobRepository.save(any(AiJob.class))).willAnswer(invocation -> {
            AiJob job = invocation.getArgument(0);
            assignId(job, 42L);
            return job;
        });

        DocumentDeleteResponse response = service.delete(15L);

        // 수정(S15P11B106-195): 걷어낼 근거가 있으면 여기서 지우지 않는다. DELETING 으로 표시만 하고
        //   워커가 Wiki 걷어내기에 성공한 뒤에 행과 파일을 지운다.
        assertThat(response.deleted()).isFalse();
        assertThat(response.reprocessRequired()).isTrue();
        assertThat(response.jobId()).isEqualTo("42");
        assertThat(response.scopeKey()).isEqualTo("ALL");
        assertThat(response.status()).isEqualTo("deleting");
        assertThat(document.status()).isEqualTo(DocumentStatus.DELETING);
        verify(documentRepository, never()).delete(any(Document.class));
        verify(documentFileStorage, never()).delete(anyString());

        ArgumentCaptor<AiJob> jobs = ArgumentCaptor.forClass(AiJob.class);
        verify(parseJobLauncher).launch(jobs.capture());
        assertThat(jobs.getValue().scopeKey()).isEqualTo("ALL");
        assertThat(jobs.getValue().documentIds()).containsExactly(15L);
        assertThat(planOf(jobs.getValue()).changeTypeOf(15L)).isEqualTo(WikiDocumentChangeType.DOCUMENT_REMOVED);
        assertThat(planOf(jobs.getValue()).removedParsedMarkdownOf(15L)).isEqualTo("# 취업규칙\n본문");
    }

    @Test
    @DisplayName("삭제 대기 문서가 있어도 같은 범위의 다른 문서를 별도 대기 작업으로 삭제한다")
    void queuesDeletionWhenAnotherDocumentIsDeleting() throws Exception {
        Document deleting = parsedDocument();
        assignId(deleting, 15L);
        deleting.markForDeletion();
        Document other = parsedDocument();
        assignId(other, 16L);
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(16L)).willReturn(Optional.of(other));
        given(documentFileStorage.readText("wiki/ALL/sources/15/parsed.md")).willReturn("# 두 번째 문서");
        given(aiJobRepository.save(any(AiJob.class))).willAnswer(invocation -> {
            AiJob job = invocation.getArgument(0);
            assignId(job, 43L);
            return job;
        });

        DocumentDeleteResponse response = service.delete(16L);

        assertThat(response.deleted()).isFalse();
        assertThat(response.reprocessRequired()).isTrue();
        assertThat(response.jobId()).isEqualTo("43");
        assertThat(response.status()).isEqualTo("deleting");
        assertThat(other.status()).isEqualTo(DocumentStatus.DELETING);
        verify(parseJobLauncher).launch(any(AiJob.class));
    }

    @Test
    @DisplayName("파싱 전 문서를 삭제하면 걷어낼 근거가 없어 재처리 작업 없이 바로 「지운 자료」로 보낸다")
    void deleteSkipsRemovalWhenDocumentWasNeverParsed() throws Exception {
        Document document = uploadedDocument(); // parsedPath 없음
        assignId(document, 15L);
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentRepository.findByScopeKey("ALL")).willReturn(List.of(document));

        DocumentDeleteResponse response = service.delete(15L);

        // 수정(S15P11B106-93): 재처리할 내용이 없으면 삭제는 성공(deleted=true)이되 reprocessRequired=false·
        //   jobId=null·status=skipped로 내려 "jobId=null이 정상 상황"임을 프론트가 구분할 수 있게 한다.
        assertThat(response.deleted()).isTrue();
        assertThat(response.reprocessRequired()).isFalse();
        assertThat(response.jobId()).isNull();
        assertThat(response.status()).isEqualTo("skipped");
        assertThat(response.scopeKey()).isEqualTo("ALL");
        assertThat(document.isDeleted()).isTrue();
        assertThat(document.deletedBy()).isEqualTo(10L);
        verify(documentRepository, never()).delete(any(Document.class));
        verify(parseJobLauncher, never()).launch(any(AiJob.class));
    }

    @Test
    @DisplayName("삭제 중 걷어내기 작업 생성이 실패하면 파일 삭제를 예약하지 않는다(S15P11B106-146)")
    void doesNotDeleteFilesWhenReprocessJobCreationFails() throws Exception {
        Document document = parsedDocument();
        assignId(document, 15L);
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentRepository.findByScopeKey("ALL")).willReturn(List.of(document));
        given(documentFileStorage.readText("wiki/ALL/sources/15/parsed.md")).willReturn("# 취업규칙\n본문");
        // 걷어내기 작업 저장(=DB 작업) 단계에서 예외가 나면 트랜잭션이 롤백된다.
        given(aiJobRepository.save(any(AiJob.class))).willThrow(new IllegalStateException("작업 저장 실패"));

        TransactionSynchronizationManager.initSynchronization();
        try {
            assertThatThrownBy(() -> service.delete(15L))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("작업 저장 실패");
            // 커밋 성공을 흉내 내도(실제론 롤백된다) 파일 삭제가 예약된 적이 없어 아무 파일도 지워지지 않아야 한다.
            fireAfterCommit();
            verify(documentFileStorage, never()).delete(anyString());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("「지운 자료」에 남기지 않는 삭제는 커밋된 뒤에야 파일을 지운다(S15P11B106-146)")
    void deletesFilesOnlyAfterCommit() throws Exception {
        // 수정(S15P11B106-195): 걷어낼 근거가 있는 문서는 이 경로로 오지 않는다 — 워커가 나중에
        //   지운다. 즉시 삭제는 Wiki 에 반영된 적 없는 문서(파싱 본문 없음)만 탄다. 그중에서도 공간에 들어간
        //   자료는 「지운 자료」로 가므로, 승인 전 자료처럼 올린 사람이 거둬들인 것만 바로 지운다.
        Document document = parsedDocument();
        withdrawnBeforeApproval(document);
        assignId(document, 15L);
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentRepository.findByScopeKey("ALL")).willReturn(List.of(document));
        given(documentFileStorage.readText("wiki/ALL/sources/15/parsed.md")).willReturn("   ");

        TransactionSynchronizationManager.initSynchronization();
        try {
            DocumentDeleteResponse response = service.delete(15L);
            // 커밋 전에는 파일을 지우지 않는다(경로만 예약).
            verify(documentFileStorage, never()).delete(anyString());

            fireAfterCommit(); // 커밋 성공 시뮬레이션

            verify(documentFileStorage).delete("wiki/ALL/sources/15/original.md");
            verify(documentFileStorage).delete("wiki/ALL/sources/15/parsed.md");
            assertThat(response.deleted()).isTrue();
            assertThat(response.status()).isEqualTo("skipped");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("parsedPath가 null인 문서는 커밋 후 originalPath만 지운다(S15P11B106-146)")
    void deletesOnlyOriginalWhenParsedPathIsNull() throws Exception {
        Document document = uploadedDocument(); // parsedPath 없음(파싱 전)
        document.requestApproval();
        assignId(document, 15L);
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentRepository.findByScopeKey("ALL")).willReturn(List.of(document));

        TransactionSynchronizationManager.initSynchronization();
        try {
            service.delete(15L);
            fireAfterCommit();

            verify(documentFileStorage).delete("wiki/ALL/sources/15/original.md");
            // parsedPath가 null이면 delete는 originalPath 한 번만 호출된다.
            verify(documentFileStorage, times(1)).delete(anyString());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("커밋 후 파일 삭제가 IOException으로 실패해도 삭제 API 결과를 뒤집지 않는다(S15P11B106-146)")
    void fileDeletionFailureDoesNotBreakCommittedDelete() throws Exception {
        Document document = parsedDocument();
        withdrawnBeforeApproval(document);
        assignId(document, 15L);
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentRepository.findByScopeKey("ALL")).willReturn(List.of(document));
        // 즉시 삭제 경로만 파일을 지운다 — 걷어낼 근거가 있으면 워커가 나중에 지운다(S15P11B106-195).
        given(documentFileStorage.readText("wiki/ALL/sources/15/parsed.md")).willReturn("");
        willThrow(new IOException("파일 삭제 실패")).given(documentFileStorage).delete(anyString());

        TransactionSynchronizationManager.initSynchronization();
        try {
            // 커밋 결과(응답)는 이미 정상 생성된다.
            DocumentDeleteResponse response = service.delete(15L);
            assertThat(response.deleted()).isTrue();

            // 커밋 이후 파일 삭제가 IOException으로 실패해도 예외가 새어 나가지 않는다(경고 로그만).
            assertThatCode(this::fireAfterCommit).doesNotThrowAnyException();
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    /** 등록된 트랜잭션 동기화들의 afterCommit()을 호출해 커밋 성공을 흉내 낸다. */
    private void fireAfterCommit() {
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            synchronization.afterCommit();
        }
    }

    /** 등록된 트랜잭션 동기화들의 afterCompletion(status)을 호출해 커밋/롤백 완료를 흉내 낸다. */
    private void fireAfterCompletion(int status) {
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            synchronization.afterCompletion(status);
        }
    }

    @Test
    @DisplayName("문서 목록은 공간 이름과 업로더 이름을 채워 응답한다")
    void findDocumentsFillsSpaceAndUploaderNames() throws Exception {
        Document document = Document.uploaded(
                10L, 7L, "D1-D2", "rule.md", "wiki/D1-D2/sources/15/original.md", "text/markdown", 1024L).approveOnUpload();
        assignId(document, 15L);
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findAll(any(Specification.class), any(Pageable.class)))
                .willReturn(new PageImpl<>(List.of(document), PageRequest.of(0, 20), 1));
        given(documentCategoryRepository.findAllById(any())).willReturn(List.of(category(7L, "D1-D2", "사규")));
        Member uploader = mock(Member.class);
        given(uploader.getId()).willReturn(10L);
        given(uploader.getName()).willReturn("김관리");
        given(memberRepository.findAllById(any())).willReturn(List.of(uploader));
        given(wikiScopeRepository.findAllById(any())).willReturn(List.of(TestSpaces.space(1L, 2L)));

        DocumentListResponse response =
                service.findDocuments(1, 20, "D1-D2", null, null, null, null, null, null, null, null, null, null);

        DocumentSummaryResponse item = response.items().get(0);
        assertThat(item.mimeType()).isEqualTo("text/markdown");
        assertThat(item.fileSize()).isEqualTo(1024L);
        assertThat(item.documentCategoryId()).isEqualTo("7");
        assertThat(item.documentCategoryName()).isEqualTo("사규");
        assertThat(item.spaceName()).isEqualTo(TestSpaces.space(1L, 2L).name());
        assertThat(item.uploadedBy().userId()).isEqualTo("10");
        assertThat(item.uploadedBy().name()).isEqualTo("김관리");
    }

    @Test
    @DisplayName("처리 전 문서의 분류를 확정하면 재처리 작업을 만들지 않는다(S15P11B106-276)")
    void classifiesUnprocessedDocumentWithoutReprocess() throws Exception {
        Document document = uploadedDocument(); // 확정 전 업로드: 처리 이력 없음
        assignId(document, 15L);
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentCategoryRepository.findById(7L)).willReturn(Optional.of(category(7L, "취업규칙")));

        DocumentUpdateResponse response = service.update(
                15L, new DocumentMetadataUpdateRequest(7L, "ALL"));

        assertThat(response.jobId()).isNull();
        assertThat(response.status()).isNull();
        assertThat(response.reprocessJobs()).isEmpty();
        assertThat(response.document().documentCategoryName()).isEqualTo("취업규칙");
        verify(aiJobRepository, never()).save(any(AiJob.class));
        verify(parseJobLauncher, never()).launch(any(AiJob.class));
    }

    @Test
    @DisplayName("처리 전 문서의 공간을 확정하면 파일만 옮기고 걷어내기를 하지 않는다")
    void movesFileWhenClassifyingUnprocessedDocument() throws Exception {
        Document document = uploadedDocument();
        assignId(document, 15L);
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(documentCategoryRepository.findById(7L))
                .willReturn(Optional.of(category(7L, "D1-D3", "부서규정")));
        given(documentFileStorage.moveToScope(anyString(), any(), eq("D1-D3"), eq(15L)))
                .willReturn(documentFileMutation);
        given(documentFileMutation.originalPath()).willReturn("wiki/D1-D3/sources/15/original.md");
        given(documentFileMutation.parsedPath()).willReturn(null);

        DocumentUpdateResponse response = service.update(
                15L, new DocumentMetadataUpdateRequest(7L, "D1-D3"));

        assertThat(response.jobId()).isNull();
        assertThat(document.scopeKey()).isEqualTo("D1-D3");
        assertThat(document.originalPath()).isEqualTo("wiki/D1-D3/sources/15/original.md");
        verify(documentFileStorage).moveToScope(anyString(), any(), eq("D1-D3"), eq(15L));
        verify(aiJobRepository, never()).save(any(AiJob.class));
    }

    @Test
    @DisplayName("AI 작업이 진행 중인 문서는 아직 UPLOADED 여도 지울 수 없다(S15P11B106-284)")
    void rejectsDeleteWhileJobIsActive() throws Exception {
        Document document = uploadedDocument();
        assignId(document, 15L);
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        AiJob running = AiJob.waiting(10L, "ALL", "ALL/jobs/abc", List.of(15L));
        running.claim(Instant.now().plusSeconds(60));
        given(aiJobRepository.findAllByStatusIn(any())).willReturn(List.of(running));

        assertThatThrownBy(() -> service.delete(15L))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.DOCUMENT_ALREADY_IN_JOB);
        // 지우지 않았으므로 파일도 그대로다.
        verify(documentRepository, never()).delete(any(Document.class));
    }

    @Test
    @DisplayName("확정 전 문서(카테고리 없음)도 상세 조회된다")
    void readsUnclassifiedDocumentDetail() throws Exception {
        Document document = Document.uploaded(
                10L, null, "ALL", "rule.pdf", "wiki/ALL/sources/15/original.pdf", "application/pdf", 1024L).approveOnUpload();
        assignId(document, 15L);
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));

        DocumentDetailResponse response = service.getDocument(15L);

        assertThat(response.documentCategoryId()).isNull();
        assertThat(response.documentCategoryName()).isNull();
        // 카테고리가 없으면 조회 자체를 하지 않는다 — findById(null)은 예외를 던진다.
        verify(documentCategoryRepository, never()).findById(any());
    }

    private Document uploadedDocument() {
        return Document.uploaded(
                10L,
                7L,
                "ALL",
                "rule.md",
                "wiki/ALL/sources/15/original.md",
                "text/markdown",
                1024L
        ).approveOnUpload();
    }

    /**
     * 이미 AI 작업을 거쳐 Wiki에 반영된 문서입니다. 파싱 본문 경로는 없습니다.
     *
     * <p>메타데이터 수정이 재처리·걷어내기를 일으키는 경로를 검증할 때 쓴다. 처리 이력이 없는
     * 문서(확정 전 업로드)는 그 경로를 타지 않고 분류만 확정되기 때문이다(S15P11B106-276).
     */
    private Document processedDocument() throws ReflectiveOperationException {
        Document document = uploadedDocument();
        Field refs = Document.class.getDeclaredField("documentWikiRefs");
        refs.setAccessible(true);
        refs.set(document, List.of(101L));
        return document;
    }

    /** 파싱까지 끝난 문서입니다. 걷어내기에 필요한 옛 파싱 본문 경로를 갖습니다. */
    /** 승인 전으로 되돌립니다. 실제로는 파싱 전에만 승인을 기다리지만, 즉시 지우는 경로의 파일 처리를 보려고 쓴다. */
    private static void withdrawnBeforeApproval(Document document) throws Exception {
        java.lang.reflect.Field approval = Document.class.getDeclaredField("approval");
        approval.setAccessible(true);
        approval.set(document, com.ajt.backend.domain.document.model.DocumentApproval.PENDING);
    }

    private Document parsedDocument() {
        Document document = uploadedDocument();
        document.startParsing();
        document.completeParsing("wiki/ALL/sources/15/parsed.md", List.of());
        document.completeProcessing(List.of());
        return document;
    }

    private DocumentCategory category(long id, String name) throws Exception {
        return category(id, "ALL", name);
    }

    private DocumentCategory category(long id, String scopeKey, String name) throws Exception {
        DocumentCategory category = DocumentCategory.create(scopeKey, name, null);
        assignId(category, id);
        return category;
    }

    private void assignId(Object target, long id) throws ReflectiveOperationException {
        Field idField = target.getClass().getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(target, id);
    }

    /** 작업자가 작업 행에서 읽게 될 계획입니다. */
    private static DocumentReprocessPlan planOf(AiJob job) {
        return DocumentReprocessPlan.of(job);
    }

    private void assignTime(Document document, String fieldName, Instant value) throws ReflectiveOperationException {
        Field field = Document.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(document, value);
    }
}
