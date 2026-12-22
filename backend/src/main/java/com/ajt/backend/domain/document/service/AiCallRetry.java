package com.ajt.backend.domain.document.service;

import com.ajt.backend.global.ai.client.AiClientException;
import com.ajt.backend.global.ai.client.AiClientFailureType;
import java.time.Duration;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * AI 서버가 잠깐 안 될 때 AI 작업 안에서 같은 요청을 몇 번 더 보냅니다.
 *
 * <p>닿지 않음·5xx(과부하 포함)·429 만 다시 보낸다. 요청이 잘못된 것(4xx)이나 응답을 읽을 수 없는 것은
 * 다시 보내도 같으므로 바로 실패로 남긴다. 답을 기다리다 시간이 초과된 것도 다시 보내지 않는다. AI 서버는 앞 요청을
 * 아직 하고 있을 수 있고 위키 작업을 하나씩만 하므로, 다시 보내면 버려질 일 뒤에 줄만 선다. AI 서버가 스스로 정한 시간을
 * 넘겨 5xx 로 답한 것({@code agent_timeout})도 같다. 수십 분을 세 번 되풀이하며 비용만 세 배가 된다.
 * 기다리는 시간은 보낼 때마다 두 배로 늘린다. 기다리는 동안 작업이 취소되거나
 * 다른 작업자에게 넘어갔으면 더 보내지 않는다. 그 사이 임대는 작업자가 따로 갱신한다.
 */
@Component
public class AiCallRetry {

    private static final Logger log = LoggerFactory.getLogger(AiCallRetry.class);
    private static final int TOO_MANY_REQUESTS = 429;
    /** AI 서버가 문서 크기에 맞춰 정한 시간 안에 끝내지 못했다는 실패 단계. {@code ai/src/wiki_api/errors.py} 의 값이다. */
    private static final String AGENT_TIMEOUT = "agent_timeout";

    private final int tries;
    private final Duration firstDelay;

    @Autowired
    public AiCallRetry(
            @Value("${ajt.ai-job-queue.ai-tries:3}") int tries,
            @Value("${ajt.ai-job-queue.ai-retry-delay:10s}") Duration firstDelay
    ) {
        if (tries < 1) {
            throw new IllegalArgumentException("ajt.ai-job-queue.ai-tries 는 1 이상이어야 합니다.");
        }
        this.tries = tries;
        this.firstDelay = firstDelay;
    }

    /** 다시 보내지 않습니다. */
    static AiCallRetry once() {
        return new AiCallRetry(1, Duration.ZERO);
    }

    /**
     * @param stillWanted 다시 보내기 전에 묻는다. {@code false} 면 마지막 실패를 그대로 던진다
     */
    public <T> T call(BooleanSupplier stillWanted, Supplier<T> request) {
        for (int attempt = 1; ; attempt++) {
            try {
                return request.get();
            } catch (AiClientException exception) {
                if (attempt >= tries || !isTransient(exception)) {
                    throw exception;
                }
                Duration delay = firstDelay.multipliedBy(1L << (attempt - 1));
                log.warn("AI 서버가 잠깐 응답하지 않아 {}초 뒤 다시 보냅니다({}/{}): {}",
                        delay.toSeconds(), attempt + 1, tries, exception.getMessage());
                if (!pause(delay) || !stillWanted.getAsBoolean()) {
                    throw exception;
                }
            }
        }
    }

    static boolean isTransient(AiClientException exception) {
        if (AGENT_TIMEOUT.equals(exception.failureStage())) {
            return false;
        }
        AiClientFailureType type = exception.failureType();
        return type == AiClientFailureType.CONNECTION_FAILED
                || type == AiClientFailureType.SERVER_ERROR
                || Integer.valueOf(TOO_MANY_REQUESTS).equals(exception.upstreamStatus());
    }

    /** @return 서버가 멈추느라 깨웠으면 {@code false} */
    private static boolean pause(Duration delay) {
        if (delay.isZero() || delay.isNegative()) {
            return true;
        }
        try {
            Thread.sleep(delay);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
