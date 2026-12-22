package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.AiJobStatus;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 작업자가 바꾸는 상태를 행 잠금 안에서 기록합니다.
 *
 * <p>작업자는 문서 하나에 몇 분씩 걸리므로 들고 있는 {@link AiJob} 은 금방 낡는다. 그 객체를 그대로
 * 저장하면 그 사이 관리자가 누른 취소를 덮어쓴다. 그래서 바꿀 때마다 행을 잠그고 지금 상태를 다시
 * 읽는다. 취소({@link AiJobCancelService})도 같은 행을 먼저 잠그므로 둘 중 하나만 먼저 끝난다.
 *
 * <p>잠근 뒤에는 아직 내가 주인인지도 본다. 오래 멈춘 사이 다른 작업자가 이어받았으면
 * {@link AiJobTakenOverException} 으로 되돌린다.
 */
@Component
public class AiJobProgressRecorder {

    private final AiJobRepository aiJobRepository;
    private final DocumentRepository documentRepository;

    public AiJobProgressRecorder(AiJobRepository aiJobRepository, DocumentRepository documentRepository) {
        this.aiJobRepository = aiJobRepository;
        this.documentRepository = documentRepository;
    }

    /** 문서를 다음으로 넘겨도 되는지 봅니다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public boolean isRunning(AiJob job) {
        return aiJobRepository.findById(job.id())
                .filter(current -> current.isHeldBy(job) && current.status() == AiJobStatus.PROCESSING)
                .isPresent();
    }

    /**
     * 문서 한 건의 파싱을 시작 상태로 바꿉니다.
     *
     * @return 그 사이 작업이 취소돼 시작하면 안 되면 {@code false}
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean startParsing(AiJob job, Document document) {
        if (lockHeld(job).status() != AiJobStatus.PROCESSING) {
            return false;
        }
        document.startParsing();
        documentRepository.save(document);
        return true;
    }

    /**
     * 아직 이 작업자의 작업일 때만 합니다. 작업 행을 잠근 채 하므로 그동안 다른 작업자가 이어받지 못한다.
     *
     * <p>읽어 낸 본문 파일처럼 이어받은 작업자도 같은 곳에 쓰는 것은 여기서 쓴다. AI 응답을 기다리는 사이 작업을
     * 빼앗긴 작업자가 확인 없이 쓰면 이어받은 작업자가 쓰고 위키에 반영한 파일을 덮어쓴다.
     *
     * @throws AiJobTakenOverException 다른 작업자가 이어받았거나 정리된 작업이면 하지 않고 던진다
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void whileHeld(AiJob job, Runnable action) {
        lockHeld(job);
        action.run();
    }

    /**
     * 문서 한 건의 처리를 끝내고 그 결과를 작업에 남깁니다. <b>둘은 한 트랜잭션이다.</b>
     *
     * <p>따로 저장하면 위키에는 반영됐는데 결과가 남지 않은 채 서버가 꺼질 수 있고, 이어받은 작업자가 같은
     * 문서를 한 번 더 반영한다. 취소된 작업도 이미 시작한 문서의 결과는 남긴다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void complete(AiJob job, Supplier<AiJob.DocumentParseResult> completion) {
        AiJob current = lockHeld(job);
        current.recordResult(completion.get());
    }

    /** 작업자가 손을 뗄 때 부릅니다. 모든 문서를 처리했으면 마감하고, 그 사이 취소됐으면 취소로 둔다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void finish(AiJob job) {
        AiJob current = lockHeld(job);
        if (current.status() == AiJobStatus.PROCESSING) {
            current.finish(current.documentResults());
        } else {
            // 시작하지 못하고 멈춘 삭제다. 끝까지 뺀 것은 이미 「지운 자료」로 갔거나 실패로 남았다.
            documentRepository.findAllById(current.documentIds()).stream()
                    .filter(document -> current.scopeKey().equals(document.scopeKey()))
                    .forEach(Document::stopDeleting);
            current.release();
        }
    }

    /** 문서를 처리하기 전에 작업 자체가 실패한 경우입니다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void fail(AiJob job, String reason) {
        AiJob current = lockHeld(job);
        if (current.status() == AiJobStatus.PROCESSING) {
            current.fail(reason);
        }
    }

    /** 작업 행을 잠그고 아직 이 작업자의 것인지 확인합니다. 작업 행은 언제나 문서·공간보다 먼저 잠근다. */
    AiJob lockHeld(AiJob job) {
        Optional<AiJob> current = aiJobRepository.findByIdForUpdate(job.id());
        return current.filter(found -> found.isHeldBy(job))
                .orElseThrow(() -> new AiJobTakenOverException(job.id()));
    }
}
