package com.ajt.backend.domain.wiki.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.document.service.CurrentMember;
import com.ajt.backend.domain.document.service.CurrentMemberProvider;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.domain.space.TestSpaces;
import com.ajt.backend.domain.wiki.api.WikiListResponse;
import com.ajt.backend.domain.wiki.api.WikiSummaryResponse;
import com.ajt.backend.domain.wiki.model.Wiki;
import com.ajt.backend.domain.wiki.model.WikiCategory;
import com.ajt.backend.domain.wiki.repository.WikiCategoryRepository;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import com.ajt.backend.domain.wiki.storage.WikiFileStorage;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.util.StreamUtils;

@DisplayName("Wiki 목록·검색 서비스")
class WikiQueryServiceTest {

    private final CurrentMemberProvider currentMemberProvider = mock(CurrentMemberProvider.class);
    private final WikiRepository wikiRepository = mock(WikiRepository.class);
    private final WikiCategoryRepository wikiCategoryRepository = mock(WikiCategoryRepository.class);
    private final WikiFileStorage wikiFileStorage = mock(WikiFileStorage.class);
    private final WikiScopeRepository wikiScopeRepository = mock(WikiScopeRepository.class);
    private final DocumentRepository documentRepository = mock(DocumentRepository.class);
    private final SpaceAccessPolicy spaceAccessPolicy = superAdminScopePolicy();
    private final WikiQueryService service = new WikiQueryService(
            currentMemberProvider,
            wikiRepository,
            wikiCategoryRepository,
            wikiScopeRepository,
            spaceAccessPolicy,
            new WikiDetailAssembler(wikiRepository, wikiCategoryRepository, wikiFileStorage, documentRepository)
    );

    private static SpaceAccessPolicy superAdminScopePolicy() {
        SpaceAccessPolicy policy = mock(SpaceAccessPolicy.class);
        given(policy.resolve(anyLong())).willReturn(TestSpaces.superAdmin());
        return policy;
    }

    @Test
    @DisplayName("목록의 요약은 컬럼에서 채운다")
    void listsWikis() throws Exception {
        Wiki wiki = wiki("ALL", 9L, "휴가 규정", 101L);
        wiki.assignStoragePath("wiki/ALL/pages/a3f2c1d4.md");
        wiki.changeSummary("연차와 반차 사용 기준");
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(wikiRepository.findAll(any(Specification.class), any(Pageable.class)))
                .willReturn(new PageImpl<>(List.of(wiki), PageRequest.of(0, 20), 1));
        given(wikiCategoryRepository.findAllById(any())).willReturn(List.of(wikiCategory(9L, "휴가 및 근태")));

        WikiListResponse response = service.findWikis(1, 20, null, null, null, null);

        assertThat(response.totalCount()).isEqualTo(1);
        assertThat(response.page()).isEqualTo(1);
        WikiSummaryResponse item = response.items().get(0);
        assertThat(item.wikiId()).isEqualTo("101");
        // 본문 내부 링크(pages/{pageKey}.md)를 화면이 wikiId 로 되돌리는 열쇠 (S15P11B106-300)
        assertThat(item.pageKey()).isEqualTo("a3f2c1d4");
        assertThat(item.title()).isEqualTo("휴가 규정");
        assertThat(item.summary()).isEqualTo("연차와 반차 사용 기준");
        assertThat(item.wikiCategoryId()).isEqualTo("9");
        assertThat(item.wikiCategoryName()).isEqualTo("휴가 및 근태");
        assertThat(item.scopeKey()).isEqualTo("ALL");
    }

    @Test
    @DisplayName("목차에 없는 Wiki 의 요약도 컬럼에서 읽어 채운다")
    void fillsSummaryFromColumnEvenWhenAbsentFromIndex() throws Exception {
        // 목차 파일에 이 위키 항목이 없다. 예전에는 목차에서 요약을 읽어 null 이 됐다.
        // 실데이터에서 확인된 상태다 — 시드로 만든 위키(14·15)는 목차에 들어간 적이 없어,
        // 컬럼에 요약이 있는데도 목록 화면에서 비어 보였다.
        Wiki wiki = wiki("ALL", 9L, "[샘플] 취업규칙 위키", 14L);
        wiki.changeSummary("근무·휴가·복무 규정 요약(시연용)");
        given(currentMemberProvider.currentMember())
                .willReturn(new CurrentMember(10L));
        given(wikiRepository.findAll(any(Specification.class), any(Pageable.class)))
                .willReturn(new PageImpl<>(List.of(wiki), PageRequest.of(0, 20), 1));
        given(wikiCategoryRepository.findAllById(any()))
                .willReturn(List.of(wikiCategory(9L, "샘플")));

        WikiListResponse response = service.findWikis(1, 20, null, null, null, null);

        assertThat(response.items().get(0).summary())
                .isEqualTo("근무·휴가·복무 규정 요약(시연용)");
    }

    @Test
    @DisplayName("접근 가능한 Wiki는 본문을 Markdown 파일로 내려준다")
    void downloadsWikiFileForAccessibleWiki() throws Exception {
        Wiki wiki = wiki("ALL", 9L, "휴가 규정", 101L);
        wiki.assignStoragePath();
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(wikiRepository.findById(101L)).willReturn(Optional.of(wiki));
        WikiScope scope = mock(WikiScope.class);
        given(wikiScopeRepository.findById("ALL")).willReturn(Optional.of(scope));
        given(wikiFileStorage.readWikiMarkdown(wiki.wikiPath())).willReturn("# 휴가 규정\n연차 안내");

        WikiFileDownload download = service.downloadFile(101L);

        assertThat(download.fileName()).isEqualTo("휴가 규정.md");
        assertThat(download.contentType()).isEqualTo("text/markdown; charset=UTF-8");
        String content = StreamUtils.copyToString(download.resource().getInputStream(), StandardCharsets.UTF_8);
        assertThat(content).isEqualTo("# 휴가 규정\n연차 안내");
    }

    @Test
    @DisplayName("들어가 있지 않은 공간의 Wiki는 다운로드에서도 404로 감춘다")
    void rejectsDownloadForInaccessibleScope() throws Exception {
        Wiki wiki = wiki("D2", 9L, "부서 규정", 202L);
        wiki.assignStoragePath();
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(20L));
        given(spaceAccessPolicy.resolve(20L)).willReturn(TestSpaces.memberOf("D3"));
        given(wikiRepository.findById(202L)).willReturn(Optional.of(wiki));

        assertThatThrownBy(() -> service.downloadFile(202L))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.WIKI_NOT_FOUND);
    }

    private Wiki wiki(String scopeKey, long categoryId, String title, long id) throws Exception {
        Wiki wiki = Wiki.create(scopeKey, categoryId, title);
        assignField(wiki, "id", id);
        assignField(wiki, "updatedAt", Instant.parse("2026-07-27T09:00:00Z"));
        return wiki;
    }

    private WikiCategory wikiCategory(long id, String name) throws Exception {
        WikiCategory category = WikiCategory.create("ALL", name, null);
        assignField(category, "id", id);
        return category;
    }

    private void assignField(Object target, String fieldName, Object value) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }
}
