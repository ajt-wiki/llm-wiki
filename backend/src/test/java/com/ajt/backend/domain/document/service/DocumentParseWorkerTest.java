package com.ajt.backend.domain.document.service;

import java.time.Instant;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;

import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.AiJobStatus;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentStatus;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.DocumentVersionRepository;
import com.ajt.backend.domain.document.storage.DocumentFileStorage;
import com.ajt.backend.domain.wiki.service.WikiScopeChangedException;
import com.ajt.backend.domain.wiki.service.WikiTransformationService;
import com.ajt.backend.domain.document.service.DocumentWikiTransformationTransactionService.WikiTransformationResult;
import com.ajt.backend.domain.wiki.service.WikiTransformationApplier;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.ai.client.AiClientException;
import com.ajt.backend.global.ai.client.AiClientFailureType;
import com.ajt.backend.global.ai.client.SourceParseRequest;
import com.ajt.backend.global.ai.client.SourceParseResponse;
import com.ajt.backend.global.ai.client.SourceType;
import com.ajt.backend.global.ai.client.WikiDocumentChangeType;
import com.ajt.backend.global.error.FieldErrorResponse;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.transaction.annotation.Transactional;

@DisplayName("원본문서 순차 파싱 워커")
class DocumentParseWorkerTest {

    @Test
    @DisplayName("첫 문서가 끝난 뒤 취소된 작업은 다음 문서 AI 호출을 시작하지 않는다")
    void stopsBeforeNextDocumentWhenCancellationIsObserved() throws Exception {
        Document first = document(15L, "first.md");
        Document second = document(16L, "second.md");
        AiJob job = AiJob.waiting(10L, "ALL", "wiki/ALL/jobs/1", List.of(15L, 16L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L, 16L))).willReturn(List.of(first, second));
        given(fileStorage.load(first.originalPath())).willReturn(resource("first"));
        given(aiClient.parseSource(any(SourceParseRequest.class))).willReturn(response("15", "# first"));
        given(fileStorage.storeParsedMarkdown(eq("ALL"), eq(15L), anyString()))
                .willReturn("wiki/ALL/sources/15/parsed.md");
        given(wikiTransformationService.requestForDocumentChange(anyLong(), anyLong(), anyString(), any(), anyString(), any()))
                .willReturn(versioned(transformationResponse("반영 완료")));
        given(transactionService.applyAddedDocument(anyLong(), anyString(), any())).willAnswer(invocation -> {
            job.cancel();
            return new WikiTransformationResult(List.of(101L), "반영 완료");
        });

        worker.parse(job);

        assertThat(job.status()).isEqualTo(AiJobStatus.CANCELLED);
        assertThat(job.documentResults()).singleElement()
                .satisfies(result -> assertThat(result.documentId()).isEqualTo(15L));
        org.mockito.Mockito.verify(aiClient).parseSource(org.mockito.ArgumentMatchers.argThat(
                request -> request.sourceId().equals("15")));
        org.mockito.Mockito.verify(aiClient, org.mockito.Mockito.never()).parseSource(org.mockito.ArgumentMatchers.argThat(
                request -> request.sourceId().equals("16")));
        assertThat(second.status()).isEqualTo(DocumentStatus.UPLOADED);
    }

    @Test
    @DisplayName("반영하기 전에 위키가 바뀌면 새 내용으로 다시 요청하고, 계속 바뀌면 세 번째에 실패로 남긴다")
    void requestsAgainWhenWikiChangedAndGivesUpAfterThreeAttempts() throws Exception {
        Document first = document(15L, "first.md");
        Document second = document(16L, "second.md");
        AiJob job = AiJob.waiting(10L, "ALL", "wiki/ALL/jobs/1", List.of(15L, 16L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L, 16L))).willReturn(List.of(first, second));
        given(fileStorage.load(anyString())).willReturn(resource("본문"));
        given(aiClient.parseSource(any(SourceParseRequest.class))).willReturn(response("15", "# 본문"));
        given(fileStorage.storeParsedMarkdown(eq("ALL"), anyLong(), anyString()))
                .willReturn("wiki/ALL/sources/parsed.md");
        given(wikiTransformationService.requestForDocumentChange(
                anyLong(), anyLong(), anyString(), any(), anyString(), any()))
                .willReturn(versioned(transformationResponse("반영 완료")));
        given(transactionService.applyAddedDocument(eq(15L), eq("ALL"), any()))
                .willThrow(new WikiScopeChangedException())
                .willReturn(new WikiTransformationResult(List.of(101L), "반영 완료"));
        given(transactionService.applyAddedDocument(eq(16L), eq("ALL"), any()))
                .willThrow(new WikiScopeChangedException());

        worker.parse(job);

        assertReflected(job, 15L);
        assertThat(second.status()).isEqualTo(DocumentStatus.FAILED);
        assertThat(second.failureReason()).contains("Wiki 공간이 변경");
        org.mockito.Mockito.verify(transactionService, org.mockito.Mockito.times(2))
                .applyAddedDocument(eq(15L), eq("ALL"), any());
        org.mockito.Mockito.verify(transactionService, org.mockito.Mockito.times(3))
                .applyAddedDocument(eq(16L), eq("ALL"), any());
    }

    @Test
    @DisplayName("처리할 수 없는 상태의 문서가 섞여도 작업이 처리 중으로 굳지 않는다")
    void finishesJobWhenDocumentCannotStart() throws Exception {
        Document deleting = document(15L, "deleting.md");
        deleting.markForDeletion();
        AiJob job = AiJob.waiting(10L, "ALL", "wiki/ALL/jobs/1", List.of(15L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L))).willReturn(List.of(deleting));

        worker.parse(job);

        assertThat(job.status()).isEqualTo(AiJobStatus.FAILED);
        assertThat(deleting.status()).isEqualTo(DocumentStatus.DELETING);
    }

    private final DocumentRepository documentRepository = org.mockito.Mockito.mock(DocumentRepository.class);
    private final AiJobRepository aiJobRepository = org.mockito.Mockito.mock(AiJobRepository.class);
    private final DocumentFileStorage fileStorage = org.mockito.Mockito.mock(DocumentFileStorage.class);
    private final AiClient aiClient = org.mockito.Mockito.mock(AiClient.class);
    private final WikiTransformationService wikiTransformationService =
            org.mockito.Mockito.mock(WikiTransformationService.class);
    private final DocumentWikiTransformationTransactionService transactionService =
            org.mockito.Mockito.mock(DocumentWikiTransformationTransactionService.class);
    private final DocumentParseWorker worker = new DocumentParseWorker(
            documentRepository,
            fileStorage,
            aiClient,
            wikiTransformationService,
            transactionService,
            new AiJobProgressRecorder(aiJobRepository, documentRepository),
            new DocumentEraser(
                    documentRepository, org.mockito.Mockito.mock(DocumentVersionRepository.class), fileStorage,
                    org.mockito.Mockito.mock(PublicationFileCleanup.class))
    );

    /** 운영처럼 AI 가 잠깐 안 될 때 세 번까지 부르되, 시험이 기다리지 않게 바로 다시 부른다. */
    private final DocumentParseWorker retryingWorker = new DocumentParseWorker(
            documentRepository,
            fileStorage,
            aiClient,
            wikiTransformationService,
            transactionService,
            new AiJobProgressRecorder(aiJobRepository, documentRepository),
            new DocumentEraser(
                    documentRepository, org.mockito.Mockito.mock(DocumentVersionRepository.class), fileStorage,
                    org.mockito.Mockito.mock(PublicationFileCleanup.class)),
            new AiCallRetry(3, java.time.Duration.ZERO)
    );

    @Test
    @DisplayName("AI 가 잠깐 응답하지 않거나 바쁘다고 하면 다시 불러 끝까지 처리한다")
    void retriesTransientAiFailures() throws Exception {
        Document document = document(15L, "first.md");
        AiJob job = AiJob.waiting(10L, "ALL", "wiki/ALL/jobs/1", List.of(15L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L))).willReturn(List.of(document));
        given(fileStorage.load(document.originalPath())).willReturn(resource("first"));
        given(aiClient.parseSource(any(SourceParseRequest.class)))
                .willThrow(status(AiClientFailureType.CONNECTION_FAILED, null))
                .willAnswer(invocation -> response("15", "# first"));
        given(fileStorage.storeParsedMarkdown(eq("ALL"), anyLong(), anyString())).willReturn("wiki/ALL/sources/p.md");
        given(wikiTransformationService.requestForDocumentChange(anyLong(), anyLong(), anyString(), any(), anyString(), any()))
                .willThrow(status(AiClientFailureType.UNEXPECTED_STATUS, 429))
                .willThrow(status(AiClientFailureType.SERVER_ERROR, 503))
                .willReturn(versioned(transformationResponse("반영")));
        given(transactionService.applyAddedDocument(anyLong(), anyString(), any()))
                .willReturn(new WikiTransformationResult(List.of(), "반영"));

        retryingWorker.parse(job);

        assertReflected(job, 15L);
        org.mockito.Mockito.verify(aiClient, org.mockito.Mockito.times(2)).parseSource(any());
        org.mockito.Mockito.verify(wikiTransformationService, org.mockito.Mockito.times(3))
                .requestForDocumentChange(anyLong(), anyLong(), anyString(), any(), anyString(), any());
    }

    @Test
    @DisplayName("시간이 초과되면 다시 부르지 않는다 — AI 서버가 앞 요청을 아직 하고 있어 뒤에 줄만 선다")
    void neverRetriesTimeouts() throws Exception {
        Document document = document(15L, "first.md");
        AiJob job = AiJob.waiting(10L, "ALL", "wiki/ALL/jobs/1", List.of(15L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L))).willReturn(List.of(document));
        given(fileStorage.load(document.originalPath())).willReturn(resource("first"));
        given(aiClient.parseSource(any(SourceParseRequest.class))).willReturn(response("15", "# first"));
        given(fileStorage.storeParsedMarkdown(eq("ALL"), anyLong(), anyString())).willReturn("wiki/ALL/sources/p.md");
        given(wikiTransformationService.requestForDocumentChange(anyLong(), anyLong(), anyString(), any(), anyString(), any()))
                .willThrow(timeout());

        retryingWorker.parse(job);

        assertThat(document.status()).isEqualTo(DocumentStatus.FAILED);
        org.mockito.Mockito.verify(wikiTransformationService, org.mockito.Mockito.times(1))
                .requestForDocumentChange(anyLong(), anyLong(), anyString(), any(), anyString(), any());
    }

    @Test
    @DisplayName("AI 서버가 정한 시간을 다 쓰고 실패하면 다시 부르지 않는다 — 수십 분을 세 번 되풀이할 뿐이다")
    void neverRetriesWhenTheAgentUsedUpItsTime() throws Exception {
        Document document = document(15L, "first.md");
        AiJob job = AiJob.waiting(10L, "ALL", "wiki/ALL/jobs/1", List.of(15L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L))).willReturn(List.of(document));
        given(fileStorage.load(document.originalPath())).willReturn(resource("first"));
        given(aiClient.parseSource(any(SourceParseRequest.class))).willReturn(response("15", "# first"));
        given(fileStorage.storeParsedMarkdown(eq("ALL"), anyLong(), anyString())).willReturn("wiki/ALL/sources/p.md");
        given(wikiTransformationService.requestForDocumentChange(anyLong(), anyLong(), anyString(), any(), anyString(), any()))
                .willThrow(failureWithStage());

        retryingWorker.parse(job);

        assertThat(document.status()).isEqualTo(DocumentStatus.FAILED);
        org.mockito.Mockito.verify(wikiTransformationService, org.mockito.Mockito.times(1))
                .requestForDocumentChange(anyLong(), anyLong(), anyString(), any(), anyString(), any());
    }

    @Test
    @DisplayName("잠깐 안 되는 것이 계속되면 세 번 부른 뒤 실패로 남기고, 요청이 잘못된 것은 다시 부르지 않는다")
    void givesUpAfterThreeTriesAndNeverRetriesPermanentFailures() throws Exception {
        Document busy = document(15L, "busy.md");
        Document wrong = document(16L, "wrong.md");
        AiJob job = AiJob.waiting(10L, "ALL", "wiki/ALL/jobs/1", List.of(15L, 16L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L, 16L))).willReturn(List.of(busy, wrong));
        given(fileStorage.load(anyString())).willReturn(resource("x"));
        given(aiClient.parseSource(any(SourceParseRequest.class))).willAnswer(invocation -> {
            throw "15".equals(invocation.<SourceParseRequest>getArgument(0).sourceId())
                    ? status(AiClientFailureType.CONNECTION_FAILED, null)
                    : status(AiClientFailureType.BAD_REQUEST, 400);
        });

        retryingWorker.parse(job);

        assertThat(busy.status()).isEqualTo(DocumentStatus.FAILED);
        assertThat(wrong.status()).isEqualTo(DocumentStatus.FAILED);
        assertThat(wrong.failureReason()).isEqualTo("AI 응답 400");
        org.mockito.Mockito.verify(aiClient, org.mockito.Mockito.times(4)).parseSource(any());
    }

    private static AiClientException status(AiClientFailureType type, Integer status) {
        return new AiClientException(type, status, null, status == null ? null : "AI 응답 " + status,
                List.<FieldErrorResponse>of(), null);
    }

    @Test
    @DisplayName("첫 문서 반영이 실패해도 다음 문서 반영을 계속한다")
    void continuesWhenFirstDocumentApplicationFails() throws Exception {
        Document first = document(15L, "first.md");
        Document second = document(16L, "second.md");
        AiJob job = AiJob.waiting(10L, "ALL", "wiki/ALL/jobs/1", List.of(15L, 16L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L, 16L))).willReturn(List.of(first, second));
        given(fileStorage.load(first.originalPath())).willReturn(resource("first"));
        given(fileStorage.load(second.originalPath())).willReturn(resource("second"));
        given(aiClient.parseSource(any(SourceParseRequest.class))).willAnswer(invocation ->
                response(invocation.<SourceParseRequest>getArgument(0).sourceId(), "# parsed"));
        given(fileStorage.storeParsedMarkdown(eq("ALL"), anyLong(), anyString()))
                .willReturn("wiki/ALL/sources/parsed.md");
        given(wikiTransformationService.requestForDocumentChange(
                anyLong(), anyLong(), anyString(), any(), anyString(), any()))
                .willReturn(versioned(new com.ajt.backend.global.ai.client.WikiTransformationResponse(
                        "변환 완료", List.of(), List.of(), List.of(), List.of())));
        given(transactionService.applyAddedDocument(eq(15L), eq("ALL"), any()))
                .willThrow(new IllegalStateException("반영 실패"));
        given(transactionService.applyAddedDocument(eq(16L), eq("ALL"), any()))
                .willReturn(new WikiTransformationResult(List.of(301L), "반영 완료"));

        worker.parse(job);

        assertThat(first.status()).isEqualTo(DocumentStatus.FAILED);
        assertThat(first.failureReason()).isEqualTo("반영 실패");
        assertReflected(job, 16L);
        org.mockito.Mockito.verify(transactionService)
                .applyAddedDocument(eq(16L), eq("ALL"), any());
    }

    @Test
    @DisplayName("문서 순차 처리 메서드는 AI 호출을 트랜잭션으로 감싸지 않는다")
    void parseDoesNotOpenTransactionAroundAiCalls() throws Exception {
        Method parse = DocumentParseWorker.class.getMethod("parse", AiJob.class);

        assertThat(parse.isAnnotationPresent(Transactional.class)).isFalse();
    }

    @Test
    @DisplayName("문서를 업로드 순서대로 파싱하고 Wiki 변환까지 마치면 완료 처리한다")
    void parsesDocumentsInUploadOrder() throws Exception {
        Document first = document(15L, "first.md");
        Document second = document(16L, "second.md");
        AiJob job = AiJob.waiting(10L, "ALL", "wiki/ALL/jobs/1", List.of(15L, 16L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L, 16L))).willReturn(List.of(second, first));
        given(fileStorage.load(first.originalPath())).willReturn(resource("first"));
        given(fileStorage.load(second.originalPath())).willReturn(resource("second"));
        given(aiClient.parseSource(any(SourceParseRequest.class))).willAnswer(invocation -> {
            SourceParseRequest request = invocation.getArgument(0);
            capturedSourceIds.add(request.sourceId());
            return response(request.sourceId(), "# " + ("15".equals(request.sourceId()) ? "first" : "second"));
        });
        given(fileStorage.storeParsedMarkdown("ALL", 15L, "# first"))
                .willReturn("wiki/ALL/sources/15/parsed.md");
        given(fileStorage.storeParsedMarkdown("ALL", 16L, "# second"))
                .willReturn("wiki/ALL/sources/16/parsed.md");
        given(wikiTransformationService.requestForDocumentChange(
                anyLong(),
                anyLong(),
                anyString(),
                any(),
                anyString(),
                any()
        )).willReturn(versioned(transformationResponse("휴가 규정을 Wiki에 반영했습니다.")));
        given(transactionService.applyAddedDocument(anyLong(), anyString(), any()))
                .willReturn(new WikiTransformationResult(List.of(101L, 205L), "휴가 규정을 Wiki에 반영했습니다."));

        worker.parse(job);

        assertThat(capturedSourceIds).containsExactly("15", "16");
        assertReflected(job, 15L);
        assertThat(first.parsedPath()).isEqualTo("wiki/ALL/sources/15/parsed.md");
        assertReflected(job, 16L);
        assertThat(second.parsedPath()).isEqualTo("wiki/ALL/sources/16/parsed.md");
        assertThat(job.status()).isEqualTo(AiJobStatus.COMPLETED);
    }

    @Test
    @DisplayName("문맥 선택 결과를 Wiki 변환 호출에 그대로 넘긴다")
    void passesSelectedWikiIdsToTransformation() throws Exception {
        Document document = document(15L, "first.md");
        AiJob job = AiJob.waiting(10L, "ALL", "wiki/ALL/jobs/1", List.of(15L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L))).willReturn(List.of(document));
        given(fileStorage.load(document.originalPath())).willReturn(resource("first"));
        given(aiClient.parseSource(any(SourceParseRequest.class)))
                .willReturn(response("15", "# 취업 규칙"));
        given(fileStorage.storeParsedMarkdown("ALL", 15L, "# 취업 규칙"))
                .willReturn("wiki/ALL/sources/15/parsed.md");
        given(wikiTransformationService.requestForDocumentChange(
                eq(42L),
                eq(15L),
                eq("ALL"),
                eq(WikiDocumentChangeType.DOCUMENT_ADDED),
                eq("# 취업 규칙"),
                eq(null)
        )).willReturn(versioned(transformationResponse("반영 완료")));
        given(transactionService.applyAddedDocument(eq(15L), eq("ALL"), any()))
                .willReturn(new WikiTransformationResult(List.of(101L), "반영 완료"));

        worker.parse(job);

        assertReflected(job, 15L);
    }

    @Test
    @DisplayName("중간 문서가 실패해도 다음 문서 파싱을 계속한다")
    void continuesAfterDocumentFailure() throws Exception {
        Document first = document(15L, "first.md");
        Document second = document(16L, "second.md");
        Document third = document(17L, "third.md");
        AiJob job = AiJob.waiting(10L, "ALL", "wiki/ALL/jobs/1", List.of(15L, 16L, 17L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L, 16L, 17L))).willReturn(List.of(first, second, third));
        given(fileStorage.load(first.originalPath())).willReturn(resource("first"));
        given(fileStorage.load(second.originalPath())).willReturn(resource("second"));
        given(fileStorage.load(third.originalPath())).willReturn(resource("third"));
        given(aiClient.parseSource(any(SourceParseRequest.class))).willAnswer(invocation -> {
            SourceParseRequest request = invocation.getArgument(0);
            capturedSourceIds.add(request.sourceId());
            if ("16".equals(request.sourceId())) {
                throw timeout();
            }
            return response(request.sourceId(), "# parsed " + request.sourceId());
        });
        given(fileStorage.storeParsedMarkdown("ALL", 15L, "# parsed 15"))
                .willReturn("wiki/ALL/sources/15/parsed.md");
        given(fileStorage.storeParsedMarkdown("ALL", 17L, "# parsed 17"))
                .willReturn("wiki/ALL/sources/17/parsed.md");
        given(wikiTransformationService.requestForDocumentChange(
                anyLong(),
                anyLong(),
                anyString(),
                any(),
                anyString(),
                any()
        )).willReturn(versioned(transformationResponse("반영 완료")));
        given(transactionService.applyAddedDocument(anyLong(), anyString(), any()))
                .willReturn(new WikiTransformationResult(List.of(300L), "반영 완료"));

        worker.parse(job);

        assertThat(capturedSourceIds).containsExactly("15", "16", "17");
        assertReflected(job, 15L);
        assertThat(second.status()).isEqualTo(DocumentStatus.FAILED);
        assertThat(second.failureReason()).isEqualTo("FastAPI 응답 시간이 초과되었습니다.");
        assertReflected(job, 17L);
        assertThat(job.status()).isEqualTo(AiJobStatus.COMPLETED);
    }

    @Test
    @DisplayName("Wiki 변환이 실패하면 해당 문서만 실패로 남기고 다음 문서를 계속 처리한다")
    void continuesAfterTransformationFailure() throws Exception {
        Document first = document(15L, "first.md");
        Document second = document(16L, "second.md");
        AiJob job = AiJob.waiting(10L, "ALL", "wiki/ALL/jobs/1", List.of(15L, 16L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L, 16L))).willReturn(List.of(first, second));
        given(fileStorage.load(first.originalPath())).willReturn(resource("first"));
        given(fileStorage.load(second.originalPath())).willReturn(resource("second"));
        given(aiClient.parseSource(any(SourceParseRequest.class))).willAnswer(invocation ->
                response(invocation.<SourceParseRequest>getArgument(0).sourceId(), "# parsed"));
        given(fileStorage.storeParsedMarkdown(eq("ALL"), anyLong(), anyString()))
                .willReturn("wiki/ALL/sources/parsed.md");
        given(wikiTransformationService.requestForDocumentChange(
                anyLong(),
                eq(15L),
                anyString(),
                any(),
                anyString(),
                any()
        )).willThrow(timeout());
        given(wikiTransformationService.requestForDocumentChange(
                anyLong(),
                eq(16L),
                anyString(),
                any(),
                anyString(),
                any()
        )).willReturn(versioned(transformationResponse("반영 완료")));
        given(transactionService.applyAddedDocument(eq(16L), eq("ALL"), any()))
                .willReturn(new WikiTransformationResult(List.of(301L), "반영 완료"));

        worker.parse(job);

        assertThat(first.status()).isEqualTo(DocumentStatus.FAILED);
        assertThat(first.failureReason()).isEqualTo("FastAPI 응답 시간이 초과되었습니다.");
        assertReflected(job, 16L);
    }

    @Test
    @DisplayName("문서가 하나라도 성공하면 작업을 완료로 끝내고 문서별 결과를 기록한다")
    void finishesJobWithDocumentResults() throws Exception {
        Document first = document(15L, "first.md");
        Document second = document(16L, "second.md");
        AiJob job = AiJob.waiting(10L, "ALL", "wiki/ALL/jobs/1", List.of(15L, 16L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L, 16L))).willReturn(List.of(first, second));
        given(fileStorage.load(first.originalPath())).willReturn(resource("first"));
        given(fileStorage.load(second.originalPath())).willReturn(resource("second"));
        given(aiClient.parseSource(any(SourceParseRequest.class))).willAnswer(invocation ->
                response(invocation.<SourceParseRequest>getArgument(0).sourceId(), "# parsed"));
        given(fileStorage.storeParsedMarkdown(eq("ALL"), anyLong(), anyString()))
                .willReturn("wiki/ALL/sources/parsed.md");
        given(wikiTransformationService.requestForDocumentChange(
                anyLong(),
                eq(15L),
                anyString(),
                any(),
                anyString(),
                any()
        )).willReturn(versioned(transformationResponse("휴가 규정을 Wiki에 반영했습니다.")));
        given(transactionService.applyAddedDocument(eq(15L), eq("ALL"), any()))
                .willReturn(new WikiTransformationResult(
                        List.of(101L),
                        List.of(new AiJob.AffectedWiki(101L, "휴가 규정")),
                        "휴가 규정을 Wiki에 반영했습니다."
                ));
        given(wikiTransformationService.requestForDocumentChange(
                anyLong(),
                eq(16L),
                anyString(),
                any(),
                anyString(),
                any()
        )).willThrow(failureWithStage());

        worker.parse(job);

        assertThat(job.status()).isEqualTo(AiJobStatus.COMPLETED);
        assertThat(job.finishedAt()).isNotNull();
        assertThat(job.failureReason()).isNull();
        assertThat(job.documentResults())
                .extracting(
                        AiJob.DocumentParseResult::documentId,
                        AiJob.DocumentParseResult::success,
                        AiJob.DocumentParseResult::summary,
                        AiJob.DocumentParseResult::failureStage
                )
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(15L, true, "휴가 규정을 Wiki에 반영했습니다.", null),
                        org.assertj.core.groups.Tuple.tuple(16L, false, null, "agent_timeout")
                );
        assertThat(job.documentResults().getFirst().affectedWikis())
                .containsExactly(new AiJob.AffectedWiki(101L, "휴가 규정"));
    }

    @Test
    @DisplayName("모든 문서가 실패하면 작업을 실패로 끝낸다")
    void failsJobWhenEveryDocumentFails() throws Exception {
        Document only = document(15L, "first.md");
        AiJob job = AiJob.waiting(10L, "ALL", "wiki/ALL/jobs/1", List.of(15L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L))).willReturn(List.of(only));
        given(fileStorage.load(only.originalPath())).willReturn(resource("first"));
        given(aiClient.parseSource(any(SourceParseRequest.class))).willThrow(timeout());

        worker.parse(job);

        assertThat(only.status()).isEqualTo(DocumentStatus.FAILED);
        assertThat(job.status()).isEqualTo(AiJobStatus.FAILED);
        assertThat(job.failureReason()).isEqualTo("FastAPI 응답 시간이 초과되었습니다.");
        assertThat(job.finishedAt()).isNotNull();
    }

    @Test
    @DisplayName("삭제된 문서는 실패로 기록하고 남은 문서를 계속 처리한다")
    void recordsMissingDocumentAsFailure() throws Exception {
        Document second = document(16L, "second.md");
        AiJob job = AiJob.waiting(10L, "ALL", "wiki/ALL/jobs/1", List.of(15L, 16L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L, 16L))).willReturn(List.of(second));
        given(fileStorage.load(second.originalPath())).willReturn(resource("second"));
        given(aiClient.parseSource(any(SourceParseRequest.class))).willReturn(response("16", "# parsed"));
        given(fileStorage.storeParsedMarkdown(eq("ALL"), anyLong(), anyString()))
                .willReturn("wiki/ALL/sources/parsed.md");
        given(wikiTransformationService.requestForDocumentChange(
                anyLong(),
                eq(16L),
                anyString(),
                any(),
                anyString(),
                any()
        )).willReturn(versioned(transformationResponse("반영 완료")));
        given(transactionService.applyAddedDocument(eq(16L), eq("ALL"), any()))
                .willReturn(new WikiTransformationResult(List.of(101L), "반영 완료"));

        worker.parse(job);

        assertThat(job.status()).isEqualTo(AiJobStatus.COMPLETED);
        assertThat(job.documentResults())
                .extracting(
                        AiJob.DocumentParseResult::documentId,
                        AiJob.DocumentParseResult::success,
                        AiJob.DocumentParseResult::failureReason
                )
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(15L, false, "문서를 찾을 수 없습니다."),
                        org.assertj.core.groups.Tuple.tuple(16L, true, null)
                );
    }

    @Test
    @DisplayName("문서 저장소 조회 자체가 실패하면 작업 자체를 실패로 끝낸다")
    void failsJobWhenRepositoryFails() throws Exception {
        AiJob job = AiJob.waiting(10L, "ALL", "wiki/ALL/jobs/1", List.of(15L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L)))
                .willThrow(new IllegalStateException("DB 연결 실패"));

        worker.parse(job);

        assertThat(job.status()).isEqualTo(AiJobStatus.FAILED);
        assertThat(job.failureReason()).startsWith("작업 대상 문서를 읽지 못했습니다");
        assertThat(job.documentResults()).isEmpty();
    }

    private AiClientException failureWithStage() {
        return new AiClientException(
                AiClientFailureType.SERVER_ERROR,
                500,
                "WIKI_TRANSFORMATION_FAILED",
                "Wiki 변환에 실패했습니다.",
                List.<FieldErrorResponse>of(),
                null,
                "agent_timeout"
        );
    }

    private final List<String> capturedSourceIds = new ArrayList<>();

    private AiClientException timeout() {
        return new AiClientException(
                AiClientFailureType.TIMEOUT,
                null,
                null,
                "FastAPI 응답 시간이 초과되었습니다.",
                List.<FieldErrorResponse>of(),
                null
        );
    }

    @Test
    @DisplayName("걷어내기 계획이면 파싱하지 않고 작업의 범위에서 문서를 제거한다")
    void removesDocumentFromJobScopeWithoutParsing() throws Exception {
        // 범위 변경 재처리 시점에는 문서가 이미 새 범위(D1-D3)로 옮겨져 있다.
        Document document = document(15L, "rule.md");
        setScopeKey(document, "D1-D3");
        AiJob job = AiJob.waiting(10L, "ALL", "ALL/jobs/1", List.of(15L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L))).willReturn(List.of(document));
        given(wikiTransformationService.requestForDocumentChange(
                anyLong(), anyLong(), anyString(), any(), any(), anyString()))
                .willReturn(versioned(transformationResponse("걷어내기 완료")));
        given(transactionService.applyRemovedDocument(anyLong(), anyString(), any()))
                .willReturn(new WikiTransformationResult(List.of(101L), "걷어내기 완료"));

        given(transactionService.pruneFullyDependentWikis(any(), anyLong(), any()))
                .willReturn(new WikiTransformationApplier.PruneResult(List.of(), 0, 0, 1));

        DocumentReprocessPlan.removed(15L, "# 옛 취업규칙\n본문").recordTo(job);
        worker.parse(job);

        // 파싱·파일 접근이 전혀 없다 — 원본은 이미 새 범위로 옮겨졌다.
        org.mockito.Mockito.verify(aiClient, org.mockito.Mockito.never())
                .parseSource(any(SourceParseRequest.class));
        org.mockito.Mockito.verify(fileStorage, org.mockito.Mockito.never())
                .storeParsedMarkdown(anyString(), anyLong(), anyString());

        // 문맥 선택·변환 모두 문서의 현재 범위가 아니라 작업의 범위를 대상으로 한다.
        org.mockito.Mockito.verify(wikiTransformationService).requestForDocumentChange(
                eq(42L), eq(15L), eq("ALL"), eq(WikiDocumentChangeType.DOCUMENT_REMOVED),
                eq(null), eq("# 옛 취업규칙\n본문"));
        org.mockito.Mockito.verify(transactionService).applyRemovedDocument(15L, "ALL", versioned(transformationResponse("걷어내기 완료")));

        // 문서 상태는 새 범위 작업이 관리한다 — 걷어내기가 건드리지 않는다.
        assertThat(document.status()).isEqualTo(DocumentStatus.UPLOADED);
        assertThat(job.status()).isEqualTo(AiJobStatus.COMPLETED);
    }

    @Test
    @DisplayName("삭제 대기 문서는 걷어내기가 성공한 뒤에 「지운 자료」로 보내고, 파일은 30일 동안 남긴다")
    void deletesTheRowAndFilesOnlyAfterTheRemovalSucceeds() throws Exception {
        Document document = document(15L, "rule.md");
        document.markForDeletion();
        AiJob job = AiJob.waiting(10L, "ALL", "ALL/jobs/1", List.of(15L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L))).willReturn(List.of(document));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(wikiTransformationService.requestForDocumentChange(
                anyLong(), anyLong(), anyString(), any(), any(), anyString()))
                .willReturn(versioned(transformationResponse("걷어내기 완료")));
        given(transactionService.applyRemovedDocument(anyLong(), anyString(), any()))
                .willReturn(new WikiTransformationResult(List.of(101L), "걷어내기 완료"));

        given(transactionService.pruneFullyDependentWikis(any(), anyLong(), any()))
                .willReturn(new WikiTransformationApplier.PruneResult(List.of(), 0, 0, 1));

        DocumentReprocessPlan.removed(15L, "# 옛 취업규칙\n본문").recordTo(job);
        worker.parse(job);

        // 걷어내기가 끝난 뒤에야 지운다 — 되돌릴 수 없는 일이 마지막이다 (S15P11B106-195).
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(transactionService, documentRepository);
        order.verify(transactionService).applyRemovedDocument(anyLong(), anyString(), any());
        order.verify(documentRepository).save(document);
        assertThat(document.isDeleted()).isTrue();
        assertThat(document.deletedBy()).as("작업을 건 사람이 지운 사람이다").isEqualTo(10L);
        assertThat(document.documentWikiRefs()).isEmpty();
        org.mockito.Mockito.verify(documentRepository, org.mockito.Mockito.never()).delete(any(Document.class));
        org.mockito.Mockito.verify(fileStorage, org.mockito.Mockito.never()).delete(anyString());
        assertThat(job.status()).isEqualTo(AiJobStatus.COMPLETED);
    }

    @Test
    @DisplayName("걷어내기가 실패하면 행과 파일을 그대로 두고 문서를 실패로 남긴다")
    void keepsTheDocumentWhenTheRemovalFails() throws Exception {
        Document document = document(15L, "rule.md");
        document.markForDeletion();
        AiJob job = AiJob.waiting(10L, "ALL", "ALL/jobs/1", List.of(15L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L))).willReturn(List.of(document));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(wikiTransformationService.requestForDocumentChange(
                anyLong(), anyLong(), anyString(), any(), any(), anyString()))
                .willThrow(timeout());

        given(transactionService.pruneFullyDependentWikis(any(), anyLong(), any()))
                .willReturn(new WikiTransformationApplier.PruneResult(List.of(), 0, 0, 1));

        DocumentReprocessPlan.removed(15L, "# 옛 취업규칙\n본문").recordTo(job);
        worker.parse(job);

        // 원본이 남아 있어야 관리자가 다시 삭제할 수 있다 — 이것이 이 설계의 요점이다.
        org.mockito.Mockito.verify(documentRepository, org.mockito.Mockito.never())
                .delete(any(Document.class));
        org.mockito.Mockito.verify(fileStorage, org.mockito.Mockito.never()).delete(anyString());
        assertThat(document.status()).isEqualTo(DocumentStatus.FAILED);
        assertThat(document.failureReason()).isNotBlank();
    }

    @Test
    @DisplayName("프리패스 Wiki 삭제 후 AI 걷어내기가 실패해도 이미 삭제된 Wiki 이력은 남긴다")
    void keepsPrunedWikiHistoryWhenLaterRemovalFails() throws Exception {
        Document document = document(15L, "rule.md");
        document.markForDeletion();
        AiJob job = AiJob.waiting(10L, "ALL", "ALL/jobs/1", List.of(15L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L))).willReturn(List.of(document));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(transactionService.pruneFullyDependentWikis(any(), eq(15L), any()))
                .willReturn(new WikiTransformationApplier.PruneResult(
                        List.of(new WikiTransformationApplier.PrunedWiki(201L, "정보보안 정책")),
                        0, 0, 1));
        given(wikiTransformationService.requestForDocumentChange(
                anyLong(), anyLong(), anyString(), any(), any(), anyString()))
                .willThrow(timeout());

        DocumentReprocessPlan.removed(15L, "# 옛 정책\n본문").recordTo(job);
        worker.parse(job);

        assertThat(job.documentResults().getFirst().success()).isFalse();
        assertThat(job.documentResults().getFirst().affectedWikis())
                .containsExactly(new AiJob.AffectedWiki(201L, "정보보안 정책", true));
    }

    @Test
    @DisplayName("범위 변경 걷어내기는 문서를 지우지 않는다 — 삭제 대기가 아니다")
    void scopeChangeRemovalDoesNotDeleteTheDocument() throws Exception {
        // 범위 변경에서 문서는 이미 새 범위로 옮겨져 DELETING 이 아니다. 지우면 안 된다.
        Document document = document(15L, "rule.md");
        setScopeKey(document, "D1-D3");
        AiJob job = AiJob.waiting(10L, "ALL", "ALL/jobs/1", List.of(15L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L))).willReturn(List.of(document));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(wikiTransformationService.requestForDocumentChange(
                anyLong(), anyLong(), anyString(), any(), any(), anyString()))
                .willReturn(versioned(transformationResponse("걷어내기 완료")));
        given(transactionService.applyRemovedDocument(anyLong(), anyString(), any()))
                .willReturn(new WikiTransformationResult(List.of(101L), "걷어내기 완료"));

        given(transactionService.pruneFullyDependentWikis(any(), anyLong(), any()))
                .willReturn(new WikiTransformationApplier.PruneResult(List.of(), 0, 0, 1));

        DocumentReprocessPlan.removed(15L, "# 옛 취업규칙\n본문").recordTo(job);
        worker.parse(job);

        org.mockito.Mockito.verify(documentRepository, org.mockito.Mockito.never())
                .delete(any(Document.class));
        assertThat(document.status()).isEqualTo(DocumentStatus.UPLOADED);
    }

    @Test
    @DisplayName("걷어낼 근거가 있었는데 Wiki 변경이 비면 문서를 지우지 않고 실패로 남긴다")
    void keepsTheDocumentWhenTheRemovalChangedNothing() throws Exception {
        // 원본만 사라지고 Wiki 에 근거가 남는 복구 불가능한 상태를 막는다 (S15P11B106-225).
        Document document = document(15L, "rule.md");
        document.markForDeletion();
        AiJob job = AiJob.waiting(10L, "ALL", "ALL/jobs/1", List.of(15L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L))).willReturn(List.of(document));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        // AI 가 변경을 하나도 주지 않았다.
        given(wikiTransformationService.requestForDocumentChange(
                anyLong(), anyLong(), anyString(), any(), any(), anyString()))
                .willReturn(versioned(transformationResponse("걷어낼 내용을 찾지 못했습니다")));
        // 그런데 이 문서를 근거로 삼던 Wiki 가 2건 있었다.
        given(transactionService.applyRemovedDocument(anyLong(), anyString(), any()))
                .willReturn(new WikiTransformationResult(List.of(), "걷어낼 내용을 찾지 못했습니다", 2));

        given(transactionService.pruneFullyDependentWikis(any(), anyLong(), any()))
                .willReturn(new WikiTransformationApplier.PruneResult(List.of(), 0, 0, 1));

        DocumentReprocessPlan.removed(15L, "# 옛 취업규칙\n본문").recordTo(job);
        worker.parse(job);

        org.mockito.Mockito.verify(documentRepository, org.mockito.Mockito.never())
                .delete(any(Document.class));
        org.mockito.Mockito.verify(fileStorage, org.mockito.Mockito.never()).delete(anyString());
        assertThat(document.status()).isEqualTo(DocumentStatus.FAILED);
        assertThat(document.failureReason()).contains("걷어낼 내용을 찾지 못했습니다");
    }

    @Test
    @DisplayName("근거로 삼던 Wiki가 없으면 AI를 부르지 않고 걷어내기를 성공으로 마감한다")
    void deletesTheDocumentWhenNoWikiReferencedIt() throws Exception {
        // 파싱은 됐지만 Wiki 에 반영된 적이 없는 문서다. 걷어낼 것이 애초에 없다 —
        // 프리패스가 그 사실을 아니까 LLM 을 부를 이유가 없다.
        Document document = document(15L, "rule.md");
        document.markForDeletion();
        AiJob job = AiJob.waiting(10L, "ALL", "ALL/jobs/1", List.of(15L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L))).willReturn(List.of(document));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(transactionService.pruneFullyDependentWikis(any(), anyLong(), any()))
                .willReturn(new WikiTransformationApplier.PruneResult(List.of(), 0, 0, 0));

        DocumentReprocessPlan.removed(15L, "# 옛 취업규칙\n본문").recordTo(job);
        worker.parse(job);

        org.mockito.Mockito.verify(wikiTransformationService, org.mockito.Mockito.never())
                .requestForDocumentChange(anyLong(), anyLong(), anyString(), any(), any(), anyString());
        assertThat(document.isDeleted()).isTrue();
        assertThat(job.status()).isEqualTo(AiJobStatus.COMPLETED);
    }

    @Test
    @DisplayName("근거가 삭제 문서뿐인 위키를 프리패스가 지웠고 남은 게 없으면 AI 없이 그 사실을 요약으로 남긴다")
    void skipsAiWhenPruneRemovedEveryReferencingWiki() throws Exception {
        // 2026-08-07 데드락 시나리오: 링크받는 페이지의 삭제를 에이전트에게 맡기지 않는다.
        Document document = document(15L, "rule.md");
        document.markForDeletion();
        AiJob job = AiJob.waiting(10L, "ALL", "ALL/jobs/1", List.of(15L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L))).willReturn(List.of(document));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(transactionService.pruneFullyDependentWikis(any(), eq(15L), any()))
                .willReturn(new WikiTransformationApplier.PruneResult(
                        List.of(new WikiTransformationApplier.PrunedWiki(201L, "AJT 정보보안 기본 정책")),
                        1, 0, 0));

        DocumentReprocessPlan.removed(15L, "# 옛 정책\n본문").recordTo(job);
        worker.parse(job);

        org.mockito.Mockito.verify(wikiTransformationService, org.mockito.Mockito.never())
                .requestForDocumentChange(anyLong(), anyLong(), anyString(), any(), any(), anyString());
        assertThat(document.isDeleted()).isTrue();
        assertThat(job.status()).isEqualTo(AiJobStatus.COMPLETED);
        assertThat(job.documentResults().get(0).summary())
                .contains("AJT 정보보안 기본 정책")
                .contains("링크 표기를 정리했습니다");
    }

    @Test
    @DisplayName("프리패스가 지운 위키가 있고 걷어낼 위키도 남았으면 AI 요약 앞에 프리패스 요약을 붙인다")
    void prependsPruneSummaryWhenAiPathFollows() throws Exception {
        Document document = document(15L, "rule.md");
        document.markForDeletion();
        AiJob job = AiJob.waiting(10L, "ALL", "ALL/jobs/1", List.of(15L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L))).willReturn(List.of(document));
        given(documentRepository.findById(15L)).willReturn(Optional.of(document));
        given(transactionService.pruneFullyDependentWikis(any(), eq(15L), any()))
                .willReturn(new WikiTransformationApplier.PruneResult(
                        List.of(new WikiTransformationApplier.PrunedWiki(201L, "정보보안 정책")),
                        0, 0, 1));
        given(wikiTransformationService.requestForDocumentChange(
                anyLong(), anyLong(), anyString(), any(), any(), anyString()))
                .willReturn(versioned(transformationResponse("남은 인용을 걷어냈습니다")));
        given(transactionService.applyRemovedDocument(anyLong(), anyString(), any()))
                .willReturn(new WikiTransformationResult(
                        List.of(101L),
                        List.of(new AiJob.AffectedWiki(101L, "취업규칙")),
                        "남은 인용을 걷어냈습니다"));

        DocumentReprocessPlan.removed(15L, "# 옛 정책\n본문").recordTo(job);
        worker.parse(job);

        assertThat(job.status()).isEqualTo(AiJobStatus.COMPLETED);
        assertThat(job.documentResults().get(0).summary())
                .contains("정보보안 정책")
                .contains("남은 인용을 걷어냈습니다");
        assertThat(job.documentResults().get(0).affectedWikis()).containsExactly(
                new AiJob.AffectedWiki(201L, "정보보안 정책", true),
                new AiJob.AffectedWiki(101L, "취업규칙", false));
    }

    @Test
    @DisplayName("교체 계획이면 새 파일을 파싱해 교체 전 본문과 함께 document_replaced로 보낸다")
    void sendsReplacedChangeTypeWithBothBodies() throws Exception {
        Document document = document(15L, "updated.md");
        AiJob job = AiJob.waiting(10L, "ALL", "ALL/jobs/1", List.of(15L));
        stored(job);
        given(documentRepository.findAllById(List.of(15L))).willReturn(List.of(document));
        given(fileStorage.load(document.originalPath())).willReturn(resource("new"));
        given(fileStorage.storeParsedMarkdown(eq("ALL"), eq(15L), anyString()))
                .willReturn("wiki/ALL/sources/15/parsed.md");
        given(aiClient.parseSource(any(SourceParseRequest.class))).willReturn(response("15", "# 새 취업규칙"));
        given(wikiTransformationService.requestForDocumentChange(
                anyLong(), anyLong(), anyString(), any(), anyString(), any()))
                .willReturn(versioned(transformationResponse("교체 반영 완료")));
        given(transactionService.applyAddedDocument(anyLong(), anyString(), any()))
                .willReturn(new WikiTransformationResult(List.of(101L), "교체 반영 완료"));

        DocumentReprocessPlan.replaced(15L, "# 옛 취업규칙").recordTo(job);
        worker.parse(job);

        // 문맥 선택·변환 모두 새 본문과 교체 전 본문을 함께 실어야 한다.
        org.mockito.Mockito.verify(wikiTransformationService).requestForDocumentChange(
                eq(42L), eq(15L), eq("ALL"), eq(WikiDocumentChangeType.DOCUMENT_REPLACED),
                eq("# 새 취업규칙"), eq("# 옛 취업규칙"));
        assertReflected(job, 15L);
    }

    private void setScopeKey(Document document, String scopeKey) throws ReflectiveOperationException {
        Field field = Document.class.getDeclaredField("scopeKey");
        field.setAccessible(true);
        field.set(document, scopeKey);
    }

    private Document document(long id, String name) throws ReflectiveOperationException {
        Document document = Document.uploaded(
                10L,
                7L,
                "ALL",
                name,
                "wiki/ALL/sources/" + id + "/original.md",
                "text/markdown",
                100L
        ).approveOnUpload();
        assignId(document, id);
        return document;
    }

    private ByteArrayResource resource(String content) {
        return new ByteArrayResource(content.getBytes());
    }

    private SourceParseResponse response(String sourceId, String parsedMarkdown) {
        return new SourceParseResponse("req-" + sourceId, SourceType.WIKI, sourceId, parsedMarkdown, List.of());
    }

    /** 작업 행을 저장소에 둡니다. 작업자는 상태를 바꿀 때마다 이 행을 잠그고 다시 읽는다. */
    private void stored(AiJob job) throws Exception {
        assignId(job, 42L);
        job.claim(Instant.now().plusSeconds(60));
        given(aiJobRepository.findById(42L)).willReturn(Optional.of(job));
        given(aiJobRepository.findByIdForUpdate(42L)).willReturn(Optional.of(job));
    }

    /** 문서를 완료로 바꾸는 일은 반영 트랜잭션이 한다. 여기서는 그 트랜잭션이 가짜라 작업에 남은 결과를 본다. */
    private static void assertReflected(AiJob job, long documentId) {
        assertThat(job.documentResults())
                .filteredOn(result -> result.documentId() == documentId)
                .singleElement()
                .satisfies(result -> assertThat(result.success()).isTrue());
    }

    private static com.ajt.backend.domain.wiki.service.WikiTransformationService.VersionedTransformation versioned(
            com.ajt.backend.global.ai.client.WikiTransformationResponse response
    ) {
        return new com.ajt.backend.domain.wiki.service.WikiTransformationService.VersionedTransformation(0L, response);
    }

    private com.ajt.backend.global.ai.client.WikiTransformationResponse transformationResponse(String summary) {
        return new com.ajt.backend.global.ai.client.WikiTransformationResponse(
                summary, List.of(), List.of(), List.of(), List.of());
    }

    private void assignId(Object target, long id) throws ReflectiveOperationException {
        Field idField = target.getClass().getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(target, id);
    }
}
