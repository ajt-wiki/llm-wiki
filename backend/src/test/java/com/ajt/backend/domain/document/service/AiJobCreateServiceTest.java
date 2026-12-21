package com.ajt.backend.domain.document.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.ajt.backend.domain.document.api.AiJobCreateResponse;
import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.AiJobStatus;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.domain.space.TestSpaces;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("AI 작업 생성 서비스(S15P11B106-276)")
class AiJobCreateServiceTest {

    private final CurrentMemberProvider currentMemberProvider = mock(CurrentMemberProvider.class);
    private final DocumentRepository documentRepository = mock(DocumentRepository.class);
    private final AiJobRepository aiJobRepository = mock(AiJobRepository.class);
    private final DocumentParseJobLauncher parseJobLauncher = mock(DocumentParseJobLauncher.class);
    private final SpaceAccessPolicy spaceAccessPolicy = superAdminScopePolicy();
    private final AiJobCreateService service = new AiJobCreateService(
            currentMemberProvider,
            documentRepository,
            aiJobRepository,
            parseJobLauncher,
            spaceAccessPolicy
    );

    private static SpaceAccessPolicy superAdminScopePolicy() {
        SpaceAccessPolicy policy = mock(SpaceAccessPolicy.class);
        given(policy.resolve(anyLong())).willReturn(TestSpaces.superAdmin());
        return policy;
    }

    @Test
    @DisplayName("확정된 문서들로 작업을 만들고 바로 시작한다")
    void createsAndStartsJob() throws Exception {
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        Document first = classifiedDocument(15L, "D1");
        Document second = classifiedDocument(16L, "D1");
        given(documentRepository.findAllByIdForUpdate(List.of(15L, 16L))).willReturn(List.of(first, second));
        given(aiJobRepository.save(any(AiJob.class))).willAnswer(invocation -> {
            AiJob job = invocation.getArgument(0);
            if (job.id() == null) {
                assignId(job, 42L);
            }
            return job;
        });

        AiJobCreateResponse response = service.create(List.of(15L, 16L));

        assertThat(response.jobs()).hasSize(1);
        assertThat(response.jobs().getFirst().jobId()).isEqualTo("42");
        assertThat(response.jobs().getFirst().scopeKey()).isEqualTo("D1");
        assertThat(response.jobs().getFirst().status()).isEqualTo("waiting");
        assertThat(response.jobs().getFirst().documentIds()).containsExactly("15", "16");
        verify(parseJobLauncher).launch(any(AiJob.class));
    }

    @Test
    @DisplayName("공개 범위가 섞여 있으면 범위별로 작업을 나눠 만든다")
    void splitsJobsByScope() throws Exception {
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findAllByIdForUpdate(List.of(15L, 16L)))
                .willReturn(List.of(classifiedDocument(15L, "D1"), classifiedDocument(16L, "ALL")));
        given(aiJobRepository.save(any(AiJob.class))).willAnswer(invocation -> invocation.getArgument(0));

        AiJobCreateResponse response = service.create(List.of(15L, 16L));

        assertThat(response.jobs()).hasSize(2);
        assertThat(response.jobs()).extracting("scopeKey").containsExactly("D1", "ALL");
        verify(parseJobLauncher, times(2)).launch(any(AiJob.class));
    }

    @Test
    @DisplayName("카테고리가 없는 문서가 섞여 있으면 작업을 만들지 않는다")
    void rejectsUnclassifiedDocument() throws Exception {
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        Document unclassified = document(15L, null, "ALL");
        given(documentRepository.findAllByIdForUpdate(List.of(15L))).willReturn(List.of(unclassified));

        assertThatThrownBy(() -> service.create(List.of(15L)))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.INVALID_REQUEST);
        verify(aiJobRepository, never()).save(any(AiJob.class));
        verify(parseJobLauncher, never()).launch(any(AiJob.class));
    }

    @Test
    @DisplayName("AI 가 읽는 중인 자료는 다시 넣을 수 없고, 어느 파일인지 알린다")
    void rejectsDocumentInProgress() throws Exception {
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        Document document = classifiedDocument(15L, "ALL");
        document.startParsing();
        given(documentRepository.findAllByIdForUpdate(List.of(15L))).willReturn(List.of(document));

        assertThatThrownBy(() -> service.create(List.of(15L)))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.errorCode()).isEqualTo(ErrorCode.DOCUMENT_IN_PROGRESS);
                    assertThat(error.getMessage()).contains("「rule.md」", "읽는 중");
                });
    }

    @Test
    @DisplayName("이미 위키에 반영한 자료는 다시 넣을 수 없다")
    void rejectsAlreadyProcessedDocument() throws Exception {
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        Document document = classifiedDocument(15L, "ALL");
        document.startParsing();
        document.completeParsing("wiki/ALL/sources/15/parsed.md");
        document.completeProcessing(List.of());
        given(documentRepository.findAllByIdForUpdate(List.of(15L))).willReturn(List.of(document));

        assertThatThrownBy(() -> service.create(List.of(15L)))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.errorCode()).isEqualTo(ErrorCode.DOCUMENT_ALREADY_PROCESSED);
                    assertThat(error.getMessage()).contains("「rule.md」", "이미 위키에 반영");
                });
    }

    @Test
    void rejectsGenericJobWhileReplacementIsWaiting() throws Exception {
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findAllByIdForUpdate(List.of(15L))).willReturn(List.of(classifiedDocument(15L, "ALL")));
        AiJob pending = AiJob.waiting(10L, "ALL", "wiki/ALL/sources/15/versions/next/original.md", List.of(15L));
        given(aiJobRepository.findAllByStatusIn(List.of(AiJobStatus.WAITING, AiJobStatus.PROCESSING)))
                .willReturn(List.of(pending));

        assertThatThrownBy(() -> service.create(List.of(15L)))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.errorCode()).isEqualTo(ErrorCode.DOCUMENT_ALREADY_IN_JOB);
                    assertThat(error.getMessage()).contains("「rule.md」", "AI 작업을 기다리는");
                });
        verify(aiJobRepository, never()).save(any(AiJob.class));
    }

    @Test
    @DisplayName("없는 문서 ID가 섞여 있으면 404다")
    void rejectsMissingDocument() throws Exception {
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findAllByIdForUpdate(List.of(15L, 99L)))
                .willReturn(List.of(classifiedDocument(15L, "ALL")));

        assertThatThrownBy(() -> service.create(List.of(15L, 99L)))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.DOCUMENT_NOT_FOUND);
    }

    @Test
    @DisplayName("들어가 있지 않은 공간의 문서로는 작업을 만들 수 없다(존재를 숨겨 404)")
    void cannotUseDocumentOfUnjoinedSpace() throws Exception {
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(spaceAccessPolicy.resolve(10L)).willReturn(TestSpaces.managerOf("D2"));
        given(documentRepository.findAllByIdForUpdate(List.of(15L))).willReturn(List.of(classifiedDocument(15L, "D1")));

        assertThatThrownBy(() -> service.create(List.of(15L)))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.DOCUMENT_NOT_FOUND);
    }

    @Test
    @DisplayName("관리하는 공간이 없으면 작업을 만들 수 없다")
    void rejectsNonAdmin() {
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(spaceAccessPolicy.resolve(10L)).willReturn(TestSpaces.memberOf("D1"));

        assertThatThrownBy(() -> service.create(List.of(15L)))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.FORBIDDEN);
    }

    @Test
    @DisplayName("documentIds가 비어 있으면 400이다")
    void rejectsEmptyDocumentIds() {
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));

        assertThatThrownBy(() -> service.create(List.of()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.INVALID_REQUEST);
    }

    private Document classifiedDocument(long id, String scopeKey) throws ReflectiveOperationException {
        return document(id, 7L, scopeKey);
    }

    private Document document(long id, Long categoryId, String scopeKey) throws ReflectiveOperationException {
        Document document = Document.uploaded(
                10L,
                categoryId,
                scopeKey,
                "rule.md",
                "wiki/" + scopeKey + "/sources/" + id + "/original.md",
                "text/markdown",
                1024L
        ).approveOnUpload();
        assignId(document, id);
        return document;
    }

    private void assignId(Object target, long id) throws ReflectiveOperationException {
        Field idField = target.getClass().getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(target, id);
    }

    @Test
    @DisplayName("작업은 대기 상태로 저장되고 시작은 작업자에게 맡긴다")
    void leavesCreatedJobWaiting() throws Exception {
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentRepository.findAllByIdForUpdate(List.of(15L))).willReturn(List.of(classifiedDocument(15L, "ALL")));
        List<AiJobStatus> savedStatuses = new ArrayList<>();
        given(aiJobRepository.save(any(AiJob.class))).willAnswer(invocation -> {
            AiJob job = invocation.getArgument(0);
            savedStatuses.add(job.status());
            return job;
        });

        service.create(List.of(15L));

        assertThat(savedStatuses).containsExactly(AiJobStatus.WAITING);
        verify(parseJobLauncher).launch(any(AiJob.class));
    }
}
