package com.ajt.backend.domain.document.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.ajt.backend.domain.document.api.AiJobCancelResponse;
import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.AiJobStatus;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentStatus;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.domain.space.TestSpaces;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.lang.reflect.Field;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("AI 작업 취소 서비스")
class AiJobCancelServiceTest {

    private final CurrentMemberProvider currentMemberProvider = mock(CurrentMemberProvider.class);
    private final AiJobRepository aiJobRepository = mock(AiJobRepository.class);
    private final DocumentRepository documentRepository = mock(DocumentRepository.class);
    private final AiJobCancelService service = new AiJobCancelService(
            new AiJobAccessPolicy(
                    currentMemberProvider, superAdminPolicy(), aiJobRepository),
            aiJobRepository,
            documentRepository
    );

    /** 이 시험은 작업 처리만 본다. 누가 다룰 수 있는지는 DataAccessBoundaryTest 가 확인한다. */
    private static SpaceAccessPolicy superAdminPolicy() {
        SpaceAccessPolicy policy = mock(SpaceAccessPolicy.class);
        given(policy.resolve(anyLong())).willReturn(TestSpaces.superAdmin());
        given(policy.resolve(20L)).willReturn(TestSpaces.memberOf("D1"));
        return policy;
    }

    @Test
    @DisplayName("관리자는 아직 시작하지 않은 문서를 취소하고 작업 상태를 취소로 바꾼다")
    void cancelsPendingDocumentsAndJob() throws Exception {
        AiJob job = job(42L, 15L, 16L);
        job.claim(Instant.now().plusSeconds(60));
        Document uploaded = uploadedDocument(15L, "waiting.md");
        Document processing = uploadedDocument(16L, "processing.md");
        processing.startParsing();
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(aiJobRepository.findByIdForUpdate(42L)).willReturn(Optional.of(job));
        given(documentRepository.findAllById(List.of(15L, 16L))).willReturn(List.of(uploaded, processing));

        AiJobCancelResponse response = service.cancel(42L);

        assertThat(response.jobId()).isEqualTo("42");
        assertThat(response.status()).isEqualTo("cancelled");
        assertThat(job.status()).isEqualTo(AiJobStatus.CANCELLED);
        assertThat(uploaded.status()).isEqualTo(DocumentStatus.CANCELLED);
        assertThat(processing.status()).isEqualTo(DocumentStatus.PARSING);
    }

    @Test
    @DisplayName("관리하는 공간이 없으면 AI 작업을 취소할 수 없다")
    void rejectsNonAdmin() {
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(20L));

        assertThatThrownBy(() -> service.cancel(42L))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.FORBIDDEN);
    }

    @Test
    @DisplayName("이미 취소된 작업은 다시 취소할 수 없다")
    void rejectsAlreadyCancelledJob() throws Exception {
        AiJob job = job(42L, 15L);
        job.cancel();
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(aiJobRepository.findByIdForUpdate(42L)).willReturn(Optional.of(job));

        // 화면은 이 말을 그대로 알림에 띄운다. 「리소스 상태와 충돌」 같은 말은 사용자가 알아듣지 못한다.
        assertThatThrownBy(() -> service.cancel(42L))
                .isInstanceOfSatisfying(BusinessException.class, exception -> {
                    assertThat(exception.errorCode()).isEqualTo(ErrorCode.RESOURCE_CONFLICT);
                    assertThat(exception.getMessage()).isEqualTo("이미 끝났거나 멈춘 작업이라 멈출 수 없습니다.");
                });
    }

    private AiJob job(long id, Long... documentIds) throws Exception {
        AiJob job = AiJob.waiting(10L, "ALL", "wiki/ALL/jobs/1", List.of(documentIds));
        assign(job, "id", id);
        return job;
    }

    private Document uploadedDocument(long id, String fileName) throws Exception {
        Document document = Document.uploaded(
                10L,
                7L,
                "ALL",
                fileName,
                "wiki/ALL/sources/%d/original.md".formatted(id),
                "text/markdown",
                1024L
        ).approveOnUpload();
        assign(document, "id", id);
        return document;
    }

    private void assign(Object target, String fieldName, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }
}
