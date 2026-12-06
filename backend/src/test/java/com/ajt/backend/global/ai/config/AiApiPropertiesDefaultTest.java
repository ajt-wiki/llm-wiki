package com.ajt.backend.global.ai.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

// read-timeout 을 지정하지 않았을 때 application.yml 기본값이 AI 작업 상한(30분)보다 긴지 확인한다.
@SpringBootTest(properties = {
        "ajt.ai.base-url=http://ai.example:8100",
        "ajt.ai.internal-api-key=test-key"
})
class AiApiPropertiesDefaultTest {
    private final AiApiProperties properties;

    @Autowired
    AiApiPropertiesDefaultTest(AiApiProperties properties) {
        this.properties = properties;
    }

    @Test
    void defaultReadTimeoutIsLongerThanAiRunCeiling() {
        assertThat(properties.readTimeout()).isEqualTo(Duration.ofMinutes(35));
    }
}
