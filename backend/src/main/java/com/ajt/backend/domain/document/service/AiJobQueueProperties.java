package com.ajt.backend.domain.document.service;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * AI 작업 대기열 설정입니다.
 *
 * @param enabled      이 서버가 작업을 처리할지 여부. 끄면 쌓기만 하고 다른 서버가 처리한다
 * @param workers      이 서버가 동시에 처리할 작업 수. 같은 공간의 작업은 이 값과 상관없이 하나씩만 처리한다
 * @param pollInterval 다른 서버가 쌓았거나 멈춘 작업을 확인하는 간격
 * @param lease        작업자가 이 시간 동안 갱신하지 않으면 멈춘 것으로 보는 시간
 */
@ConfigurationProperties(prefix = "ajt.ai-job-queue")
public record AiJobQueueProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("2") int workers,
        @DefaultValue("5s") Duration pollInterval,
        @DefaultValue("2m") Duration lease
) {

    public AiJobQueueProperties {
        if (workers < 1) {
            throw new IllegalArgumentException("ajt.ai-job-queue.workers 는 1 이상이어야 합니다.");
        }
    }

    /** 한두 번 늦어도 임대를 잃지 않도록 임대 시간 안에 네 번 갱신한다. */
    Duration renewInterval() {
        return lease.dividedBy(4);
    }
}
