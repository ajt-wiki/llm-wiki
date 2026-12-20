package com.ajt.backend.global.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.ajt.backend.domain.department.Department;
import com.ajt.backend.domain.member.Member;
import java.lang.reflect.Field;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 로그인 쿠키에 비밀번호 변경 번호가 담기는지 확인합니다.
 *
 * <p>번호가 없으면 비밀번호를 바꿔도 새어 나간 쿠키를 가려낼 수 없다.
 */
@DisplayName("로그인 쿠키의 비밀번호 변경 번호")
class AccessTokenCredentialVersionTest {

    private static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");

    private final AuthTokenProperties properties = new AuthTokenProperties(
            "test-access-secret", Duration.ofHours(1), "test-reset-secret", Duration.ofMinutes(30), false);
    private final AccessTokenService service = new AccessTokenService(properties, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    @DisplayName("비밀번호를 바꾸면 그 뒤에 만든 쿠키에는 올라간 번호가 담긴다")
    void tokenCarriesTheCredentialVersion() throws Exception {
        Member member = Member.approvedMember(
                new Department("개발부"), "user@ajt.com", "홍길동", "hashed", "AJT-2026-0001");
        Field id = Member.class.getDeclaredField("id");
        id.setAccessible(true);
        id.set(member, 1L);
        String before = service.createAccessToken(member);

        member.changePassword("new-hashed");
        String after = service.createAccessToken(member);

        assertThat(service.parse(before).credentialVersion()).isZero();
        assertThat(service.parse(after).credentialVersion()).isEqualTo(1);
    }

    @Test
    @DisplayName("번호를 넣기 전에 발급한 쿠키는 0번으로 읽어 배포 직후에도 로그인이 풀리지 않는다")
    void legacyTokenWithoutVersionReadsAsZero() {
        long expiresAt = NOW.plus(Duration.ofMinutes(30)).getEpochSecond();
        String legacy = service.signPayload(
                String.join("\n", "access", "1", "user@ajt.com", "member", String.valueOf(expiresAt)),
                properties.accessTokenSecret());

        AccessTokenData data = service.parse(legacy);

        assertThat(data.memberId()).isEqualTo(1L);
        assertThat(data.credentialVersion()).isZero();
    }
}
