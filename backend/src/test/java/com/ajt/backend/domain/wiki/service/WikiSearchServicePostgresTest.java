package com.ajt.backend.domain.wiki.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

import com.ajt.backend.domain.document.service.CurrentMember;
import com.ajt.backend.domain.document.service.CurrentMemberProvider;
import com.ajt.backend.domain.space.SpaceAccess;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.domain.space.SpaceRole;
import com.ajt.backend.domain.wiki.api.WikiSearchListResponse;
import com.ajt.backend.domain.wiki.api.WikiSearchResultResponse;
import com.ajt.backend.domain.wiki.repository.WikiSearchChunkRepository;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/**
 * 위키 본문 검색을 운영과 같은 PostgreSQL(pg_bigm)로 확인합니다.
 *
 * <p>찾기는 pg_bigm 인덱스({@code ft_wiki_search_content})를 타는 native 쿼리라 H2 로는 돌릴 수 없다.
 * 시험용 이미지가 운영 Dockerfile 로 만든 것이라 pg_bigm 이 들어 있다. 다른 시험이 남긴 행과 섞이지
 * 않도록 이 클래스만의 DB 를 띄운다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(WikiSearchService.class)
@DisplayName("위키 본문 검색 (PostgreSQL)")
class WikiSearchServicePostgresTest {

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

    private static final long MEMBER_ID = 7L;

    @MockitoBean private CurrentMemberProvider currentMemberProvider;
    @MockitoBean private SpaceAccessPolicy spaceAccessPolicy;

    @Autowired private WikiSearchService service;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void seed() {
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(MEMBER_ID));
        // 인사팀에는 들어가 있고 개발팀에는 들어가 있지 않다. 전체 공개는 누구나 본다.
        given(spaceAccessPolicy.resolve(MEMBER_ID))
                .willReturn(SpaceAccess.of(false, Map.of("S-hr", SpaceRole.MEMBER)));

        jdbc.execute("""
                insert into wiki_scope (scope_key, name, index_path) values
                    ('ALL', '전체 공개', '/ALL/index.md'),
                    ('S-hr', '인사팀', '/S-hr/index.md'),
                    ('S-dev', '개발팀', '/S-dev/index.md')
                """);
        jdbc.execute("""
                insert into wiki_category (wiki_category_id, scope_key, name) values
                    (1, 'ALL', '근태'), (2, 'S-hr', '복리후생'), (3, 'S-dev', '개발')
                """);
        jdbc.execute("""
                insert into wiki (wiki_id, wiki_category_id, scope_key, title, summary, wiki_path, updated_at) values
                    (1, 1, 'ALL', '연차 규정', '연차 발생과 이월', '/ALL/1.md', '2026-12-01 09:00:00'),
                    (2, 2, 'S-hr', '경조사 지원', '경조금과 경조 휴가', '/S-hr/2.md', '2026-11-01 09:00:00'),
                    (3, 3, 'S-dev', '배포 절차', null, '/S-dev/3.md', '2026-12-10 09:00:00'),
                    (4, 1, 'ALL', '재택 근무', null, '/ALL/4.md', '2026-10-01 09:00:00'),
                    (5, 2, 'S-hr', '휴가 신청 방법', null, '/S-hr/5.md', '2026-09-01 09:00:00')
                """);
        jdbc.execute("""
                insert into wiki_search_chunk (wiki_id, scope_key, chunk_index, breadcrumb, content, content_hash) values
                    (1, 'ALL', 0, '연차 규정', '# 연차 규정
                연차는 입사일을 기준으로 발생한다.', 'a'),
                    (1, 'ALL', 1, '연차 규정 > 이월', '## 이월
                미사용 연차는 **다음 해 3월**까지 이월할 수 있다.[^1]

                [^1]: 2025년 노사 합의', 'b'),
                    (2, 'S-hr', 0, '경조사 지원 > 휴가', '## 휴가
                본인이 결혼하면 경조 휴가 5일을 준다. 연차와 따로 센다.', 'c'),
                    (3, 'S-dev', 0, '배포 절차', '연차 쓰는 날에는 배포하지 않는다.', 'd'),
                    (4, 'ALL', 0, '재택 근무', '재택 근무는 VPN에 접속한 뒤 시작한다.', 'e'),
                    (5, 'S-hr', 0, '휴가 신청 방법', '신청서는 그룹웨어에서 낸다.', 'f')
                """);
    }

    private List<String> titles(WikiSearchListResponse response) {
        return response.items().stream().map(WikiSearchResultResponse::title).toList();
    }

    @Test
    @DisplayName("제목·요약에 없는 말도 본문에서 찾아, 어느 공간 어느 위키의 어느 부분인지 함께 준다")
    void findsWordsInsideTheBody() {
        WikiSearchListResponse response = service.search("이월", null, null);

        assertThat(response.items()).singleElement().satisfies(item -> {
            assertThat(item.wikiId()).isEqualTo("1");
            assertThat(item.title()).isEqualTo("연차 규정");
            assertThat(item.scopeKey()).isEqualTo("ALL");
            assertThat(item.spaceName()).isEqualTo("전체 공개");
            assertThat(item.section()).isEqualTo("이월");
            // 마크다운 기호와 주석 표시는 걷어내고, 찾은 말 둘레만 보여 준다.
            assertThat(item.snippet()).isEqualTo("미사용 연차는 다음 해 3월까지 이월할 수 있다. 2025년 노사 합의");
        });
    }

    @Test
    @DisplayName("들어가 있지 않은 공간의 위키는 본문에 같은 말이 있어도 나오지 않는다")
    void neverShowsUnreadableSpaces() {
        assertThat(service.search("배포", null, null).items()).isEmpty();
        assertThat(titles(service.search("연차", null, null)))
                .containsExactlyInAnyOrder("연차 규정", "경조사 지원")
                .doesNotContain("배포 절차");
    }

    @Test
    @DisplayName("찾는 말이 더 많이 들어 있는 위키가 앞에 온다")
    void ranksByMatchedWords() {
        // 경조사 지원: 본문에 「연차」·「휴가」 둘 다. 연차 규정: 「연차」만. 휴가 신청 방법: 「휴가」만.
        assertThat(titles(service.search("연차 휴가", null, null)).getFirst()).isEqualTo("경조사 지원");
    }

    @Test
    @DisplayName("같은 수만큼 맞으면 제목에 든 위키가 본문에만 든 위키보다 앞에 온다")
    void ranksTitleMatchesFirst() {
        assertThat(titles(service.search("휴가", null, null))).containsExactly("휴가 신청 방법", "경조사 지원");
    }

    @Test
    @DisplayName("영문은 대소문자를 가리지 않는다")
    void ignoresLatinCase() {
        assertThat(titles(service.search("vpn", null, null))).containsExactly("재택 근무");
    }

    @Test
    @DisplayName("쪽으로 나눠 주고 전체 개수를 함께 준다")
    void pagesResults() {
        WikiSearchListResponse second = service.search("연차 휴가", 2, 1);

        // 1쪽 경조사 지원(두 말) → 2쪽 연차 규정(제목, 본문도 닮음) → 3쪽 휴가 신청 방법(제목만)
        assertThat(titles(second)).containsExactly("연차 규정");
        assertThat(second.page()).isEqualTo(2);
        assertThat(second.size()).isEqualTo(1);
        assertThat(second.totalCount()).isEqualTo(3);
        assertThat(second.totalPages()).isEqualTo(3);
    }

    /** 위키 파일은 맨 앞에 YAML 머리말(--- … ---)이 있고, 색인 첫 토막에 그대로 들어간다. */
    private void seedPageWithFrontMatter() {
        jdbc.execute("""
                insert into wiki (wiki_id, wiki_category_id, scope_key, title, summary, wiki_path, updated_at) values
                    (6, 1, 'ALL', '경조사 휴가 안내', '결혼·사망 등 경조사별 휴가 일수와 신청 방법', '/ALL/6.md',
                     '2026-08-01 09:00:00')
                """);
        jdbc.execute("""
                insert into wiki_search_chunk (wiki_id, scope_key, chunk_index, breadcrumb, content, content_hash) values
                    (6, 'ALL', 0, null, '---
                title: 경조사 휴가 안내
                description: 결혼·사망 등 경조사별 휴가 일수와 신청 방법
                date: 2025-01-01
                tags: [휴가, 경조사, 근태, 근무 정책]
                category: 근무 정책
                ---
                결혼이나 상을 당하면 경조사 휴가를 따로 준다.

                ---

                경조금은 따로 안내한다.', 'g'),
                    (6, 'ALL', 1, '경조사 휴가 안내 > 일수', '## 일수
                본인 결혼은 5일, 부모상은 5일이다.', 'h')
                """);
    }

    @Test
    @DisplayName("위키 맨 앞 머리말(설명·날짜·태그·분류)에만 든 말로는 찾지 않는다")
    void ignoresWordsOnlyInFrontMatter() {
        seedPageWithFrontMatter();

        // 「근태」는 태그에만, 「category」·「date」는 머리말 이름에만 있다.
        assertThat(service.search("근태", null, null).items()).isEmpty();
        assertThat(service.search("category", null, null).items()).isEmpty();
        assertThat(service.search("date", null, null).totalCount()).isZero();
    }

    @Test
    @DisplayName("찾은 위키의 미리보기에 머리말을 보여 주지 않는다")
    void neverShowsFrontMatterInSnippet() {
        seedPageWithFrontMatter();

        WikiSearchResultResponse found = service.search("상을 당하면", null, null).items().stream()
                .filter(item -> item.wikiId().equals("6"))
                .findFirst()
                .orElseThrow();

        // 머리말 뒤 본문의 가로줄(---)까지 머리말로 떼지 않는다.
        assertThat(found.snippet())
                .isEqualTo("결혼이나 상을 당하면 경조사 휴가를 따로 준다. 경조금은 따로 안내한다.")
                .doesNotContain("description", "tags", "category", "date:", "---");
    }

    @Test
    @DisplayName("글자나 숫자가 없는 검색어는 아무것도 내지 않는다")
    void returnsNothingWithoutWords() {
        WikiSearchListResponse response = service.search(" %_! ", null, null);

        assertThat(response.items()).isEmpty();
        assertThat(response.totalCount()).isZero();
    }

    @Test
    @DisplayName("본문 찾기는 pg_bigm 인덱스를 탄다")
    void usesTheBigramIndex() {
        // 토막이 몇 개뿐이면 공간 인덱스나 순차 읽기가 더 싸다. 한 공간에 위키 토막이 많이 쌓인 상태를 만든다
        // (3천 개일 때는 한 낱말 검색에 공간 인덱스를 골랐다). 순차 읽기는 막아 인덱스끼리만 견준다.
        jdbc.execute("""
                insert into wiki_search_chunk (wiki_id, scope_key, chunk_index, breadcrumb, content, content_hash)
                select 4, 'ALL', 100 + n, '재택 근무', '근무 시간과 장소에 관한 안내 ' || n, 'x'
                from generate_series(1, 30000) as n
                """);
        jdbc.execute("analyze wiki_search_chunk");
        jdbc.execute("set local enable_seqscan = off");
        List<String> plan = new NamedParameterJdbcTemplate(jdbc).queryForList(
                "explain " + WikiSearchChunkRepository.BODY_SEARCH_PAGES + " select count(*) from pages",
                Map.of("scopeKeys", List.of("ALL", "S-hr"), "patterns", "%연차%", "words", "연차", "query", "연차"),
                String.class);

        assertThat(String.join("\n", plan)).contains("ft_wiki_search_content");
    }
}
