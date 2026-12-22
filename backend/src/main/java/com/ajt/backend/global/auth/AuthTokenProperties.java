package com.ajt.backend.global.auth;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 로그인 토큰 설정입니다.
 * 서명 키가 비어 있으면 기동을 실패시킨다. 기본값을 두면 운영에서 환경변수를 빠뜨렸을 때 소스에 적힌 키로 누구나
 * 최고관리자 토큰을 만들 수 있기 때문이다. 로컬 기본값은 application-local.yml에만 둔다.
 */
@ConfigurationProperties(prefix = "ajt.auth")
public record AuthTokenProperties(
        String accessTokenSecret,
        Duration accessTokenExpiration,
        Boolean cookieSecure
) {

    public AuthTokenProperties {
        if (accessTokenSecret == null || accessTokenSecret.isBlank()) {
            throw new IllegalStateException(
                    "ajt.auth.access-token-secret이(가) 비어 있습니다. "
                            + "운영 환경에서는 AJT_ACCESS_TOKEN_SECRET으로 반드시 지정해야 합니다.");
        }
        if (accessTokenExpiration == null) {
            accessTokenExpiration = Duration.ofHours(1);
        }
        if (cookieSecure == null) {
            cookieSecure = true;
        }
    }
}
