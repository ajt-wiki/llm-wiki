package com.ajt.backend.global.ai.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.ai.client.WikiDocumentChangeType;
import com.ajt.backend.global.ai.client.WikiTransformationRequest;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

@DisplayName("FastAPI 내부 호출 설정")
class AiApiConfigTest {

    @Configuration
    static class ObjectMapperConfig {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(ObjectMapperConfig.class, AiApiConfig.class);

    @Test
    @DisplayName("내부 API 키가 비어 있으면 기동에 실패한다")
    void failsToStartWhenInternalApiKeyIsBlank() {
        runner.withPropertyValues(
                        "ajt.ai.base-url=http://ai.example:8100",
                        "ajt.ai.internal-api-key=",
                        "ajt.ai.connect-timeout=5s",
                        "ajt.ai.read-timeout=10m")
                .run(context -> assertThat(context)
                        .hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("ajt.ai.internal-api-key"));
    }

    @Test
    @DisplayName("base-url이 비어 있으면 기동에 실패한다")
    void failsToStartWhenBaseUrlIsBlank() {
        runner.withPropertyValues(
                        "ajt.ai.base-url=",
                        "ajt.ai.internal-api-key=key",
                        "ajt.ai.connect-timeout=5s",
                        "ajt.ai.read-timeout=10m")
                .run(context -> assertThat(context)
                        .hasFailed()
                        .getFailure()
                        .rootCause()
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("ajt.ai.base-url"));
    }

    @Test
    @DisplayName("키가 있으면 공용 클라이언트와 일정 추출 클라이언트를 각각 만든다")
    void createsSeparateClientsForScheduleExtraction() {
        runner.withPropertyValues(
                        "ajt.ai.base-url=http://ai.example:8100",
                        "ajt.ai.internal-api-key=test-key",
                        "ajt.ai.connect-timeout=5s",
                        "ajt.ai.read-timeout=10m",
                        "ajt.ai.schedule-extraction-read-timeout=180s")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasBean("aiRestClient");
                    assertThat(context).hasBean("scheduleExtractionRestClient");
                    assertThat(context.getBean("aiRestClient"))
                            .isNotSameAs(context.getBean("scheduleExtractionRestClient"));
                    assertThat(context.getBean(AiApiProperties.class).scheduleExtractionReadTimeout())
                            .isEqualTo(Duration.ofSeconds(180));
                });
    }

    @Test
    @DisplayName("일정 추출 타임아웃을 지정하지 않으면 계약 상한인 180초를 쓴다")
    void defaultsScheduleExtractionTimeoutToContractLimit() {
        runner.withPropertyValues(
                        "ajt.ai.base-url=http://ai.example:8100",
                        "ajt.ai.internal-api-key=test-key",
                        "ajt.ai.connect-timeout=5s",
                        "ajt.ai.read-timeout=10m")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(AiApiProperties.class).scheduleExtractionReadTimeout())
                            .isEqualTo(Duration.ofSeconds(180));
                });
    }

    @Test
    @DisplayName("위키 변환·수정은 다른 호출보다 오래 기다린다")
    void waitsLongerForWikiWork() throws Exception {
        HttpServer slowAi = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        slowAi.createContext("/", exchange -> {
            try {
                Thread.sleep(600);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            byte[] body = """
                    {"summary": "변경이 없습니다.", "categoryChanges": [], "wikiChanges": [],
                     "relationChanges": [], "indexEntries": []}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        slowAi.start();
        try {
            runner.withPropertyValues(
                            "ajt.ai.base-url=http://localhost:" + slowAi.getAddress().getPort(),
                            "ajt.ai.internal-api-key=test-key",
                            "ajt.ai.connect-timeout=5s",
                            "ajt.ai.read-timeout=200ms")
                    .run(context -> {
                        AiClient client = context.getBean(AiClient.class);

                        assertThat(client.transformWiki(new WikiTransformationRequest(
                                "1", "2", "ALL", WikiDocumentChangeType.DOCUMENT_ADDED, "# 본문", null, "cap", 0L, null))
                                .summary()).isEqualTo("변경이 없습니다.");
                    });
        } finally {
            slowAi.stop(0);
        }
    }
}
