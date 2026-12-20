package com.ajt.backend.global.auth;

import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * 로그인에 실패한 횟수를 이메일·접속 주소별로 세어 잠시 막습니다.
 *
 * <p>막지 않으면 한 계정에 비밀번호를 끝없이 넣어 볼 수 있다. {@link PasswordResetRateLimiter}처럼
 * 메모리에 세고(서버를 다시 켜면 처음부터), 성공하면 그 이메일의 횟수를 지운다.
 *
 * <ul>
 *   <li>이메일: 15분 안에 5번 틀리면 5분 동안 막는다. 오타 몇 번으로는 막히지 않는다.</li>
 *   <li>접속 주소: 15분 안에 50번 틀리면 5분 동안 막는다. 작은 회사는 사무실 전체가 주소 하나로
 *       나가므로, 여러 사람이 가끔 틀리는 것으로는 막히지 않을 만큼 넉넉히 둔다. 한 곳에서 여러
 *       계정을 번갈아 넣어 보는 것을 막기 위한 것이다.</li>
 * </ul>
 *
 * <p>접속 주소의 성공은 횟수를 지우지 않는다. 지우면 자기 계정으로 한 번씩 로그인하며 남의 계정을
 * 계속 넣어 볼 수 있다.
 */
@Component
public class LoginAttemptLimiter {

    private static final int MAX_EMAIL_FAILURES = 5;
    private static final int MAX_ADDRESS_FAILURES = 50;
    private static final Duration WINDOW = Duration.ofMinutes(15);
    private static final Duration LOCKOUT = Duration.ofMinutes(5);
    /** 없는 이메일을 마구 넣어도 메모리가 끝없이 늘지 않게, 이만큼 쌓이면 끝난 기록을 치운다. */
    private static final int SWEEP_THRESHOLD = 10_000;

    private final Map<String, Attempts> attempts = new ConcurrentHashMap<>();
    private final Clock clock;

    public LoginAttemptLimiter(Clock clock) {
        this.clock = clock;
    }

    /** 이메일이나 접속 주소가 막혀 있으면 몇 분 뒤에 다시 하라는 429를 던진다. */
    public void checkAllowed(String email, String clientIp) {
        Instant now = clock.instant();
        Instant until = later(lockedUntil(emailKey(email), now), lockedUntil(addressKey(clientIp), now));
        if (until != null) {
            long minutes = Math.max(1, (Duration.between(now, until).toSeconds() + 59) / 60);
            throw new BusinessException(
                    ErrorCode.TOO_MANY_LOGIN_ATTEMPTS,
                    "로그인 시도가 너무 많습니다. %d분 뒤에 다시 시도해 주세요.".formatted(minutes));
        }
    }

    /** 틀린 횟수를 하나 늘리고, 한도에 닿으면 그때부터 막는다. */
    public void recordFailure(String email, String clientIp) {
        Instant now = clock.instant();
        fail(emailKey(email), MAX_EMAIL_FAILURES, now);
        fail(addressKey(clientIp), MAX_ADDRESS_FAILURES, now);
        if (attempts.size() > SWEEP_THRESHOLD) {
            attempts.values().removeIf(entry -> entry.isOver(now));
        }
    }

    /** 로그인에 성공하면 그 이메일의 틀린 횟수를 지운다. */
    public void recordSuccess(String email) {
        attempts.remove(emailKey(email));
    }

    private void fail(String key, int max, Instant now) {
        if (key == null) {
            return;
        }
        attempts.compute(key, (k, entry) -> {
            Attempts current = entry == null || entry.isOver(now) ? new Attempts(now.plus(WINDOW)) : entry;
            current.failures++;
            if (current.failures >= max) {
                current.lockedUntil = now.plus(LOCKOUT);
            }
            return current;
        });
    }

    private Instant lockedUntil(String key, Instant now) {
        if (key == null) {
            return null;
        }
        Attempts entry = attempts.get(key);
        if (entry == null || entry.lockedUntil == null || !now.isBefore(entry.lockedUntil)) {
            return null;
        }
        return entry.lockedUntil;
    }

    private static Instant later(Instant first, Instant second) {
        if (first == null) {
            return second;
        }
        if (second == null) {
            return first;
        }
        return first.isAfter(second) ? first : second;
    }

    private static String emailKey(String email) {
        return email == null ? null : "email:" + email;
    }

    private static String addressKey(String clientIp) {
        return clientIp == null || clientIp.isBlank() ? null : "ip:" + clientIp;
    }

    private static final class Attempts {
        private final Instant windowEndsAt;
        private int failures;
        // compute 밖에서 checkAllowed 가 읽으므로 다른 스레드가 바꾼 값이 바로 보이게 한다.
        private volatile Instant lockedUntil;

        private Attempts(Instant windowEndsAt) {
            this.windowEndsAt = windowEndsAt;
        }

        /** 막힌 시간이 끝났거나, 막히지 않은 채 세는 기간이 지났으면 새로 센다. */
        private boolean isOver(Instant now) {
            if (lockedUntil != null) {
                return !now.isBefore(lockedUntil);
            }
            return now.isAfter(windowEndsAt);
        }
    }
}
