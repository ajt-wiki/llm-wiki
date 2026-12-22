package com.ajt.backend.global.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** 운영에서 서명 키를 빠뜨리면 소스에 적힌 키로 뜨지 않고 멈추는지, 실제 설정 파일로 확인합니다. */
@DisplayName("로그인 토큰 서명 키")
class AuthTokenPropertiesTest {

    private final ApplicationContextRunner application = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(Config.class);

    @Test
    @DisplayName("운영 프로필에서 키가 없으면 서버가 뜨지 않는다")
    void productionRequiresSecret() {
        application.withPropertyValues("spring.profiles.active=prod").run(context ->
                assertThat(context).getFailure().rootCause()
                        .hasMessageContaining("ajt.auth.access-token-secret"));
    }

    @Test
    @DisplayName("환경 변수를 빈 값으로 넣어도 서버가 뜨지 않는다")
    void blankSecretIsRejected() {
        application.withPropertyValues("spring.profiles.active=prod", "ajt.auth.access-token-secret= ")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("키를 주면 운영에서도 뜨고, 로컬은 키 없이도 뜬다")
    void startsWithSecretOrLocally() {
        application.withPropertyValues("spring.profiles.active=prod", "ajt.auth.access-token-secret=given")
                .run(context -> assertThat(context.getBean(AuthTokenProperties.class).accessTokenSecret())
                        .isEqualTo("given"));
        application.withPropertyValues("spring.profiles.active=local")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Configuration
    @EnableConfigurationProperties(AuthTokenProperties.class)
    static class Config {
    }
}
