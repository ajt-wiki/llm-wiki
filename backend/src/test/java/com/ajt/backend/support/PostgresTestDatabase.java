package com.ajt.backend.support;

import java.nio.file.Path;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/**
 * 운영과 같은 스키마({@code docs/db/erd.sql})를 넣은 PostgreSQL 하나를 시험들이 함께 씁니다.
 *
 * <p>행 잠금·부분 유니크 인덱스·{@code SKIP LOCKED} 는 H2 로는 운영과 같은지 확인할 수 없다.
 * 동시성 시험은 모두 이 DB 로 돌린다. 쓰는 클래스에는 {@code @Testcontainers(disabledWithoutDocker = true)}
 * 를 붙여 Docker 가 없는 환경에서 건너뛰게 한다.
 */
public final class PostgresTestDatabase {

    private static PostgreSQLContainer<?> container;

    private PostgresTestDatabase() {
    }

    @SuppressWarnings("resource")
    private static synchronized PostgreSQLContainer<?> started() {
        if (container == null) {
            container = new PostgreSQLContainer<>(
                    DockerImageName.parse(
                                    new ImageFromDockerfile("ajt-postgres-bigm-test", false)
                                            .withDockerfile(Path.of("../docker/postgres/Dockerfile"))
                                            .get())
                            .asCompatibleSubstituteFor("postgres"))
                    .withCopyFileToContainer(
                            MountableFile.forHostPath("../docs/db/erd.sql"),
                            "/docker-entrypoint-initdb.d/01-schema.sql");
            container.start();
        }
        return container;
    }

    public static void register(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> started().getJdbcUrl());
        registry.add("spring.datasource.username", () -> started().getUsername());
        registry.add("spring.datasource.password", () -> started().getPassword());
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
        // 시험 클래스마다 스프링 문맥과 연결 풀이 따로 생겨 DB 하나를 함께 쓴다. 쉬는 연결을 쥐고 있지 않게 해
        // 클래스가 늘어도 PostgreSQL 연결 한도(100)를 넘지 않게 한다.
        registry.add("spring.datasource.hikari.minimum-idle", () -> "1");
        registry.add("spring.datasource.hikari.idle-timeout", () -> "10000");
    }
}
