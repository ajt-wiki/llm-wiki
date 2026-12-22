package com.ajt.backend.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ajt.backend.BackendApplication;
import com.ajt.backend.support.PostgresTestDatabase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 운영 설정(prod)에서 DB 구조가 코드와 다르면 서버가 뜨지 않는지 확인합니다.
 *
 * <p>{@code docs/db/changes/} 는 사람이 적용한다. 빠뜨린 채 떠 버리면 배포는 성공으로 끝나고 그 표를 쓰는 요청만 실패한다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DisplayName("운영 시작과 DB 구조")
class SchemaValidationStartupTest {

    private static final String DATABASE = "schema_validation";

    @TempDir Path storage;

    private final Map<String, String> settings = new HashMap<>();

    @BeforeEach
    void createDatabase() throws Exception {
        PostgresTestDatabase.register((name, value) -> settings.put(name, String.valueOf(value.get())));
        // 시험용 DB 가 정하는 값이 아니라 운영 설정에 적힌 값을 본다.
        settings.remove("spring.jpa.hibernate.ddl-auto");
        execute("DROP DATABASE IF EXISTS " + DATABASE + " WITH (FORCE)");
        execute("CREATE DATABASE " + DATABASE);
        settings.compute("spring.datasource.url", (name, url) -> url.replaceFirst("/[^/?]+(\\?|$)", "/" + DATABASE + "$1"));
        execute(Files.readString(Path.of("../docs/db/erd.sql")));
    }

    @Test
    @DisplayName("erd.sql 그대로면 뜬다")
    void startsWithCurrentSchema() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.isActive()).isTrue();
        }
    }

    @Test
    @DisplayName("DB 변경을 빠뜨려 열이 없으면 뜨지 않는다")
    void refusesToStartWithoutColumn() throws Exception {
        execute("ALTER TABLE ai_job DROP COLUMN restart_count");

        assertThatThrownBy(() -> start().close()).hasStackTraceContaining("restart_count");
    }

    private ConfigurableApplicationContext start() {
        // 배포와 같이 켠다. 빌더의 profiles() 는 기본값 local 에 더해져 로컬의 create-drop 이 표를 만들어 버린다.
        settings.put("spring.profiles.active", "prod");
        settings.put("server.port", "0");
        settings.put("ajt.ai.internal-api-key", "test-internal-key");
        settings.put("ajt.auth.access-token-secret", "test-access-token-secret");
        settings.put("ajt.document.storage.root-path", storage.toString());
        settings.put("ajt.inquiry.storage.root-path", storage.resolve("inquiries").toString());
        return new SpringApplicationBuilder(BackendApplication.class)
                .run(settings.entrySet().stream()
                        .map(entry -> "--" + entry.getKey() + "=" + entry.getValue())
                        .toArray(String[]::new));
    }

    private void execute(String sql) throws Exception {
        try (Connection connection = DriverManager.getConnection(
                        settings.get("spring.datasource.url"),
                        settings.get("spring.datasource.username"),
                        settings.get("spring.datasource.password"));
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
