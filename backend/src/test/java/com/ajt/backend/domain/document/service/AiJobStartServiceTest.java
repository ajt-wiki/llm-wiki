package com.ajt.backend.domain.document.service;

import java.time.Instant;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.ajt.backend.domain.member.ScopeAccess;
import com.ajt.backend.domain.member.DepartmentScopePolicy;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.document.api.AiJobStartResponse;
import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.AiJobStatus;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("AI 작업 시작 서비스")
class AiJobStartServiceTest {

    private final CurrentMemberProvider currentMemberProvider = mock(CurrentMemberProvider.class);
    private final AiJobRepository aiJobRepository = mock(AiJobRepository.class);
    private final DocumentParseJobLauncher parseJobLauncher = mock(DocumentParseJobLauncher.class);
    private final AiJobStartService service = new AiJobStartService(
            new AiJobAccessPolicy(
                    currentMemberProvider, superAdminPolicy(), aiJobRepository, mock(WikiScopeRepository.class)), aiJobRepository, parseJobLauncher);

    /** 이 시험은 작업 처리만 본다. 누가 다룰 수 있는지는 DataAccessBoundaryTest 가 확인한다. */
    private static DepartmentScopePolicy superAdminPolicy() {
        DepartmentScopePolicy policy = mock(DepartmentScopePolicy.class);
        given(policy.resolve(anyLong())).willReturn(ScopeAccess.superAdmin());
        return policy;
    }

    @Test
    @DisplayName("대기 작업을 시작하라는 요청은 작업자를 깨우고 상태는 작업자가 바꾼다")
    void wakesWorkerForWaitingJob() throws Exception {
        givenAdmin();
        AiJob job = waitingJob(42L);
        given(aiJobRepository.findById(42L)).willReturn(Optional.of(job));

        AiJobStartResponse response = service.start(42L);

        assertThat(response.jobId()).isEqualTo("42");
        assertThat(response.status()).isEqualTo("waiting");
        verify(parseJobLauncher).launch(job);
    }

    @Test
    @DisplayName("화면을 보는 사이 작업자가 먼저 집은 작업을 시작하라고 해도 오류가 아니다")
    void acceptsAlreadyRunningJob() throws Exception {
        givenAdmin();
        AiJob job = waitingJob(42L);
        job.claim(Instant.now().plusSeconds(60));
        given(aiJobRepository.findById(42L)).willReturn(Optional.of(job));

        assertThat(service.start(42L).status()).isEqualTo("processing");
    }

    @Test
    @DisplayName("끝난 작업은 다시 시작할 수 없다")
    void rejectsFinishedJob() throws Exception {
        givenAdmin();
        AiJob job = waitingJob(42L);
        job.cancel();
        given(aiJobRepository.findById(42L)).willReturn(Optional.of(job));

        assertThatThrownBy(() -> service.start(42L))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.RESOURCE_CONFLICT);
        verify(parseJobLauncher, never()).launch(any(AiJob.class));
    }

    @Test
    @DisplayName("존재하지 않는 작업은 시작할 수 없다")
    void rejectsUnknownJob() {
        givenAdmin();
        given(aiJobRepository.findById(42L)).willReturn(Optional.empty());

        assertThatThrownBy(() -> service.start(42L))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.AI_JOB_NOT_FOUND);
    }

    @Test
    @DisplayName("관리자가 아니면 작업을 시작할 수 없다")
    void rejectsNonAdmin() {
        given(currentMemberProvider.currentMember())
                .willReturn(new CurrentMember(10L, CurrentMemberRole.EMPLOYEE));

        assertThatThrownBy(() -> service.start(42L))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.FORBIDDEN);
        verify(parseJobLauncher, never()).launch(any(AiJob.class));
    }

    private void givenAdmin() {
        given(currentMemberProvider.currentMember())
                .willReturn(new CurrentMember(10L, CurrentMemberRole.ADMIN));
    }

    private AiJob waitingJob(long jobId) throws ReflectiveOperationException {
        AiJob job = AiJob.waiting(10L, "ALL", "ALL/jobs/1", List.of(15L, 16L));
        Field idField = AiJob.class.getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(job, jobId);
        return job;
    }
}
