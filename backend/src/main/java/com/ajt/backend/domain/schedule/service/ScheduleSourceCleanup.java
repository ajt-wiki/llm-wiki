package com.ajt.backend.domain.schedule.service;

import com.ajt.backend.domain.schedule.repository.ScheduleRepository;
import com.ajt.backend.domain.schedule.storage.ScheduleSourceFileStorage;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 같은 원본문서에서 나온 마지막 일정이 사라지면 원본·파싱 파일을 지웁니다.
 *
 * <p>남은 일정을 커밋한 <b>뒤에</b> 센다. 커밋 전에 파일부터 지우면 삭제가 취소됐을 때 파일만 사라진다. 커밋 전에 세면 마지막
 * 두 일정을 동시에 지울 때 서로 상대 일정이 남았다고 보고 둘 다 파일을 두고 간다. 커밋한 뒤에 세면 늦게 커밋한 쪽은 반드시
 * 0 을 본다. 한 문서의 일정은 추출할 때 한 번에 저장하고 나중에 더하지 않으므로, 0 이 된 뒤 다시 늘지도 않는다.
 */
@Component
@RequiredArgsConstructor
class ScheduleSourceCleanup {

    private static final Logger log = LoggerFactory.getLogger(ScheduleSourceCleanup.class);

    private final ScheduleRepository scheduleRepository;
    private final ScheduleSourceFileStorage fileStorage;

    /** 일정을 지우는 트랜잭션 안에서 부릅니다. */
    void deleteAfterCommit(String sourceGroupKey) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                deleteIfUnused(sourceGroupKey);
            }
        });
    }

    private void deleteIfUnused(String sourceGroupKey) {
        try {
            if (scheduleRepository.countBySourceGroupKey(sourceGroupKey) == 0) {
                fileStorage.deleteSourceGroup(sourceGroupKey);
            }
        } catch (IOException | RuntimeException exception) {
            // 일정은 이미 지워졌으므로 요청을 실패로 돌리지 않는다. 남은 파일을 찾을 수 있게 적어 둔다.
            log.warn("일정 원본 파일을 지우지 못했습니다. sourceGroupKey={}", sourceGroupKey, exception);
        }
    }
}
