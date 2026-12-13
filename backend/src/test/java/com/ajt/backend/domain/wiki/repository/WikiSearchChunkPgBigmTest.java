package com.ajt.backend.domain.wiki.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.ajt.backend.domain.wiki.model.WikiSearchChunk;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/**
 * pg_bigm 전문 검색의 유일한 회귀 테스트입니다.
 *
 * <p>이 저장소의 다른 테스트는 H2({@code MODE=MySQL})로 돌지만 pg_bigm 은 H2 에 없습니다.
 * MySQL {@code ngram} 시절 이 native 쿼리는 <b>회귀 테스트가 없었습니다</b> — 호출부
 * 테스트가 리포지토리를 mock 했고, H2 에서는 {@code Function "match" not found} 로 실행조차
 * 되지 않았습니다. 그래서 이 한 클래스만 실제 PostgreSQL 로 돕니다.
 *
 * <p>스키마는 운영과 같은 경로로 넣습니다 — {@code docs/db/erd.sql} 을
 * {@code docker-entrypoint-initdb.d} 에 그대로 먹입니다. ERD 가 깨지면 여기서 먼저 터집니다.
 *
 * <p>docker 가 없는 환경에서는 {@code @Testcontainers} 가 이 클래스를 통째로 건너뜁니다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@DisplayName("wiki_search_chunk pg_bigm 검색")
class WikiSearchChunkPgBigmTest {

    @Container
    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse(
                            new ImageFromDockerfile("ajt-postgres-bigm-test", false)
                                    .withDockerfile(Path.of("../docker/postgres/Dockerfile"))
                                    .get())
                    .asCompatibleSubstituteFor("postgres"))
            .withCopyFileToContainer(
                    MountableFile.forHostPath("../docs/db/erd.sql"),
                    "/docker-entrypoint-initdb.d/01-schema.sql");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
    }

    @Autowired
    private WikiSearchChunkRepository repository;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void seed() {
        jdbc.execute("delete from wiki_search_chunk");
        jdbc.execute("delete from wiki");
        jdbc.execute("delete from wiki_category");
        jdbc.execute("delete from wiki_scope");
        jdbc.execute("""
                insert into wiki_scope (scope_key, visibility_type, index_path) values
                    ('ALL', 'ALL', '/ALL/index.md'),
                    ('D1', 'DEPARTMENT', '/D1/index.md')
                """);
        jdbc.execute("""
                insert into wiki_category (wiki_category_id, scope_key, name) values
                    (1, 'ALL', '휴가 정책'), (2, 'D1', '부서 정책')
                """);
        jdbc.execute("""
                insert into wiki (wiki_id, wiki_category_id, scope_key, title, wiki_path, content_hash) values
                    (1, 1, 'ALL', '연차 규정', '/ALL/leave.md', 'h1'),
                    (2, 2, 'D1', '부서 연차', '/D1/leave.md', 'h2')
                """);
        jdbc.execute("""
                insert into wiki_search_chunk
                    (wiki_id, scope_key, chunk_index, breadcrumb, content, content_hash) values
                    (1, 'ALL', 0, '연차 규정 > 발생', '연차를 사용하려면 승인이 필요하다.', 'c0'),
                    (1, 'ALL', 1, '연차 규정 > 이월', '미사용 연차는 다음 해 3월까지 이월할 수 있다.', 'c1'),
                    (1, 'ALL', 2, '경비 정책 > 환급', '영수증은 30일 이내에 제출한다. 환급률 100%_기준.', 'c2'),
                    (2, 'D1', 0, '부서 연차 > 신청', '부서 연차는 팀장 승인을 받는다.', 'c3')
                """);
    }

    /**
     * 공백으로 나눈 어절마다 {@code %어절%} 을 만들어 공백으로 잇습니다. 이스케이프가 필요 없는
     * 질의용이고, 운영 경로의 패턴 생성은 {@code InternalWikiQueryService} 에 있습니다.
     */
    private List<WikiSearchChunk> search(String scopeKey, String query, int limit) {
        String patterns = Arrays.stream(query.trim().split("\\s+"))
                .map(word -> "%" + word + "%")
                .collect(Collectors.joining(" "));
        return repository.searchByScopeKey(scopeKey, patterns, query, limit);
    }

    @Test
    @DisplayName("조사가 붙은 본문을 어근으로 찾는다 — MySQL ngram 이 풀던 바로 그 문제")
    void findsInflectedKorean() {
        assertThat(search("ALL", "연차", 10))
                .extracting(WikiSearchChunk::chunkIndex)
                .containsExactlyInAnyOrder(0L, 1L);
    }

    @Test
    @DisplayName("다른 스코프의 청크는 절대 섞이지 않는다")
    void neverLeaksAcrossScopes() {
        assertThat(search("ALL", "팀장", 10)).isEmpty();
        assertThat(search("D1", "연차", 10))
                .singleElement()
                .extracting(WikiSearchChunk::wikiId)
                .isEqualTo(2L);
    }

    @Test
    @DisplayName("어절이 여럿이면 하나라도 맞는 청크를 낸다 — 붙어 있지 않아도 된다")
    void matchesAnyWordNotOnlyTheWholePhrase() {
        // 「연차 영수증」은 본문 어디에도 붙어 있지 않다. 질의 전체를 한 패턴으로 묶던 판본은
        // 이것을 0건으로 돌려줬다 (S15P11B106-261 에서 MySQL 쪽을 고친 결함과 같은 것).
        assertThat(search("ALL", "연차 영수증", 10))
                .extracting(WikiSearchChunk::chunkIndex)
                .containsExactlyInAnyOrder(0L, 1L, 2L);
    }

    @Test
    @DisplayName("어절이 하나도 없으면(빈 패턴) 아무것도 내지 않는다")
    void returnsNothingForNoWords() {
        // 질의가 기호뿐이면 서비스가 빈 문자열을 넘긴다. 전체 일치로 새면 안 된다.
        assertThat(repository.searchByScopeKey("ALL", "", "%%", 10)).isEmpty();
    }

    @Test
    @DisplayName("limit 을 넘겨받은 만큼만 돌려준다")
    void honoursLimit() {
        assertThat(search("ALL", "연차", 1)).hasSize(1);
    }

    @Test
    @DisplayName("LIKE 메타문자가 든 질의가 전체 일치로 새지 않는다")
    void escapesLikeMetacharacters() {
        // 이스케이프된 '%' 는 본문의 진짜 '%' 한 글자에만 맞는다.
        // 이스케이프가 빠지면 전체 일치가 되어 ALL 스코프 세 건이 다 나온다.
        assertThat(repository.searchByScopeKey("ALL", "%\\%%", "%", 10))
                .extracting(WikiSearchChunk::chunkIndex)
                .containsExactly(2L);
        assertThat(repository.searchByScopeKey("ALL", "%100\\%\\_기준%", "100%_기준", 10))
                .extracting(WikiSearchChunk::chunkIndex)
                .containsExactly(2L);
    }
}
