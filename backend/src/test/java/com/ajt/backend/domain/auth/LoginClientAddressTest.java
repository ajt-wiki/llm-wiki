package com.ajt.backend.domain.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * 로그인 시도 제한이 사용자의 실제 주소로 세는지 실제 서버로 확인합니다.
 *
 * <p>운영에서는 모든 요청이 앞단 nginx 를 거쳐 백엔드가 보는 주소가 nginx 하나뿐이다. nginx 가 붙인
 * {@code X-Forwarded-For} 를 읽지 않으면, 한 사람이 많이 틀린 것으로 회사 전체의 로그인이 막힌다.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "ajt.local-data.enabled=false"
)
@DisplayName("로그인 시도 제한의 접속 주소")
class LoginClientAddressTest {

    @LocalServerPort
    int port;

    private final HttpClient client = HttpClient.newHttpClient();

    @Test
    @DisplayName("앞단 nginx 가 알려 준 주소별로 세어, 많이 틀린 주소만 막고 다른 사람은 막지 않는다")
    void countsFailuresPerForwardedClientAddress() throws Exception {
        for (int i = 0; i < 50; i++) {
            login("nobody" + i + "@ajt.com", "203.0.113.7");
        }

        assertThat(login("someone@ajt.com", "203.0.113.7").statusCode()).isEqualTo(429);
        assertThat(login("someone@ajt.com", "203.0.113.8").statusCode()).isEqualTo(401);
    }

    private HttpResponse<String> login(String email, String forwardedFor) throws Exception {
        return client.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auth/login"))
                        .header("Content-Type", "application/json")
                        .header("X-Forwarded-For", forwardedFor)
                        .POST(BodyPublishers.ofString(
                                "{\"email\":\"" + email + "\",\"password\":\"Wrong-password1!\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
