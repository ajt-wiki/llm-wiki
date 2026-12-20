package com.ajt.backend.global.auth;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 로그인 실패를 이메일·접속 주소의 쌍, 접속 주소, 이메일별로 세어 잠시 막는지 확인합니다.
 *
 * <p>막지 않으면 같은 계정에 비밀번호를 끝없이 넣어 볼 수 있다. 이메일만으로 막으면 남이 일부러 틀려
 * 다른 사람(최고관리자)을 계속 못 들어오게 할 수 있다.
 */
@DisplayName("로그인 시도 제한")
class LoginAttemptLimiterTest {

    private static final String EMAIL = "kim@ajt.com";
    private static final String IP = "203.0.113.7";
    private static final String OTHER_IP = "198.51.100.99";

    private MutableClock clock;
    private LoginAttemptLimiter limiter;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-12-20T00:00:00Z"));
        limiter = new LoginAttemptLimiter(clock);
    }

    @Test
    @DisplayName("같은 주소에서 같은 이메일로 5번 틀리면 그 주소에서 5분 동안 막고 몇 분 남았는지 알려 준다")
    void locksEmailAtAddressAfterFiveFailures() {
        failTimes(EMAIL, IP, 4);
        assertThatCode(() -> limiter.checkAllowed(EMAIL, IP)).doesNotThrowAnyException();

        limiter.recordFailure(EMAIL, IP);

        assertLocked(EMAIL, IP, "로그인 시도가 너무 많습니다. 5분 뒤에 다시 시도해 주세요.");
        clock.advance(Duration.ofSeconds(150));
        assertLocked(EMAIL, IP, "로그인 시도가 너무 많습니다. 3분 뒤에 다시 시도해 주세요.");
    }

    @Test
    @DisplayName("남이 다른 주소에서 내 이메일로 일부러 틀려도 나는 내 자리에서 로그인할 수 있다")
    void failuresElsewhereDoNotLockTheOwner() {
        failTimes(EMAIL, IP, 5);

        assertThatCode(() -> limiter.checkAllowed(EMAIL, OTHER_IP)).doesNotThrowAnyException();
        assertThatCode(() -> limiter.checkAllowed("other@ajt.com", IP)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("여러 주소에서 한 이메일로 15분 안에 100번 틀리면 어느 주소에서든 그 이메일을 막는다")
    void locksEmailEverywhereAfterDistributedGuessing() {
        // 주소마다 4번씩이라 주소별 한도에는 닿지 않는다.
        for (int i = 0; i < 99; i++) {
            limiter.recordFailure(EMAIL, "203.0.113." + (i / 4));
        }
        assertThatCode(() -> limiter.checkAllowed(EMAIL, OTHER_IP)).doesNotThrowAnyException();

        limiter.recordFailure(EMAIL, "203.0.113.200");

        assertLocked(EMAIL, OTHER_IP, "로그인 시도가 너무 많습니다. 5분 뒤에 다시 시도해 주세요.");
    }

    @Test
    @DisplayName("막힌 시간이 지나면 다시 시도할 수 있다")
    void unlocksAfterLockout() {
        failTimes(EMAIL, IP, 5);

        clock.advance(Duration.ofMinutes(5).plusSeconds(1));

        assertThatCode(() -> limiter.checkAllowed(EMAIL, IP)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("로그인에 성공하면 그 주소에서 그 이메일로 틀린 횟수를 지운다")
    void successResetsFailuresOfThatPair() {
        failTimes(EMAIL, IP, 4);
        limiter.recordSuccess(EMAIL, IP);
        failTimes(EMAIL, IP, 4);

        assertThatCode(() -> limiter.checkAllowed(EMAIL, IP)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("한참 전에 틀린 것은 세지 않는다")
    void forgetsOldFailures() {
        failTimes(EMAIL, IP, 4);
        clock.advance(Duration.ofMinutes(16));
        failTimes(EMAIL, IP, 4);

        assertThatCode(() -> limiter.checkAllowed(EMAIL, IP)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("한 주소에서 여러 이메일로 50번 틀리면 그 주소를 막고, 다른 주소는 막지 않는다")
    void locksAddressAfterManyFailuresAcrossEmails() {
        for (int i = 0; i < 50; i++) {
            limiter.recordFailure("user" + i + "@ajt.com", IP);
        }

        assertLocked("new@ajt.com", IP, "로그인 시도가 너무 많습니다. 5분 뒤에 다시 시도해 주세요.");
        assertThatCode(() -> limiter.checkAllowed("new@ajt.com", "203.0.113.8")).doesNotThrowAnyException();
    }

    private void failTimes(String email, String ip, int times) {
        for (int i = 0; i < times; i++) {
            limiter.recordFailure(email, ip);
        }
    }

    private void assertLocked(String email, String ip, String message) {
        assertThatThrownBy(() -> limiter.checkAllowed(email, ip))
                .isInstanceOf(BusinessException.class)
                .hasMessage(message)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.TOO_MANY_LOGIN_ATTEMPTS);
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        private void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public Instant instant() {
            return instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}
