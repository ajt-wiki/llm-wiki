package com.ajt.backend.domain.wiki.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.ajt.backend.domain.department.Department;
import com.ajt.backend.domain.department.DepartmentRepository;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.member.Role;
import com.ajt.backend.domain.space.SpaceMember;
import com.ajt.backend.domain.space.SpaceMemberRepository;
import com.ajt.backend.domain.space.SpaceRole;
import com.ajt.backend.domain.wiki.api.WikiCategoryListResponse;
import com.ajt.backend.domain.wiki.api.WikiDetailResponse;
import com.ajt.backend.domain.wiki.api.WikiSpaceListResponse;
import com.ajt.backend.domain.wiki.model.Wiki;
import com.ajt.backend.domain.wiki.model.WikiCategory;
import com.ajt.backend.domain.wiki.repository.WikiCategoryRepository;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

/**
 * Wiki 조회(공간·카테고리·상세) 서비스 통합 테스트입니다.
 * 실제 H2 DB로 접근 권한 필터(FR-ACL-002)와 공간·카테고리·상세 매핑을 검증합니다.
 * 현재 사용자는 SecurityContext에 심어 CurrentMemberProvider가 읽도록 합니다.
 */
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "ajt.local-data.enabled=false"
})
@Transactional
class WikiReadQueryServiceTest {

    private final WikiQueryService wikiQueryService;
    private final WikiScopeRepository wikiScopeRepository;
    private final WikiRepository wikiRepository;
    private final WikiCategoryRepository wikiCategoryRepository;
    private final DepartmentRepository departmentRepository;
    private final MemberRepository memberRepository;
    private final SpaceMemberRepository spaceMemberRepository;
    private final PasswordEncoder passwordEncoder;

    @Autowired
    WikiReadQueryServiceTest(
            WikiQueryService wikiQueryService,
            WikiScopeRepository wikiScopeRepository,
            WikiRepository wikiRepository,
            WikiCategoryRepository wikiCategoryRepository,
            DepartmentRepository departmentRepository,
            MemberRepository memberRepository,
            SpaceMemberRepository spaceMemberRepository,
            PasswordEncoder passwordEncoder
    ) {
        this.wikiQueryService = wikiQueryService;
        this.wikiScopeRepository = wikiScopeRepository;
        this.wikiRepository = wikiRepository;
        this.wikiCategoryRepository = wikiCategoryRepository;
        this.departmentRepository = departmentRepository;
        this.memberRepository = memberRepository;
        this.spaceMemberRepository = spaceMemberRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("공간 목록은 전체 공개 공간과 들어가 있는 공간만, 이름과 위키 수와 함께 보여준다")
    void findSpacesShowsAllAndJoinedSpaces() {
        Member member = memberRepository.save(employee(company(), "emp@ajt.com", "홍길동", "AJT-2026-0001"));
        wikiScopeRepository.save(WikiScope.all());
        WikiScope joined = join(member, "신제품 출시", SpaceRole.MANAGER);
        wikiScopeRepository.save(WikiScope.create("인사 평가"));
        saveWiki(joined.scopeKey(), 1L, "휴가 규정");
        saveWiki(joined.scopeKey(), 1L, "근태 관리");
        authenticate(member);

        WikiSpaceListResponse response = wikiQueryService.findAccessibleSpaces();

        assertThat(response.items()).extracting("name", "canManage", "wikiCount")
                .containsExactly(tuple("전체 공개", false, 0L), tuple("신제품 출시", true, 2L));
    }

    @Test
    @DisplayName("최고관리자에게도 들어가지 않은 공간은 위키 목록에 나오지 않는다")
    void findSpacesHidesUnjoinedSpaceFromSuperAdmin() {
        Member admin = memberRepository.save(admin(company(), "admin@ajt.com", "김관리"));
        wikiScopeRepository.save(WikiScope.all());
        wikiScopeRepository.save(WikiScope.create("인사 평가"));
        authenticate(admin);

        assertThat(wikiQueryService.findAccessibleSpaces().items()).extracting("name", "canManage")
                .containsExactly(tuple("전체 공개", true));
    }

    @Test
    @DisplayName("카테고리 목록은 접근 가능한 공간의 카테고리를 이름순으로 반환한다")
    void findCategoriesReturnsSortedForAccessibleScope() {
        // 전체 공개 공간의 카테고리 두 개를 이름 오름차순으로 반환한다.
        Department dev = departmentRepository.save(new Department("개발부"));
        Member employee = memberRepository.save(employee(dev, "emp@ajt.com", "홍길동", "AJT-2026-0001"));
        wikiScopeRepository.save(WikiScope.all());
        wikiCategoryRepository.save(WikiCategory.create("ALL", "휴가 및 근태", null));
        wikiCategoryRepository.save(WikiCategory.create("ALL", "보안 정책", null));
        authenticate(employee);

        WikiCategoryListResponse response = wikiQueryService.findCategories("ALL");

        assertThat(response.items()).extracting("name").containsExactly("보안 정책", "휴가 및 근태");
    }

    @Test
    @DisplayName("카테고리 목록은 들어가 있지 않은 공간을 404로 숨긴다")
    void findCategoriesHidesInaccessibleScope() {
        Department dev = departmentRepository.save(new Department("개발부"));
        Member employee = memberRepository.save(employee(dev, "emp@ajt.com", "홍길동", "AJT-2026-0001"));
        WikiScope hrScope = wikiScopeRepository.save(WikiScope.create("인사 평가"));
        authenticate(employee);

        assertThatThrownBy(() -> wikiQueryService.findCategories(hrScope.scopeKey()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.WIKI_SCOPE_NOT_FOUND);
    }

    @Test
    @DisplayName("카테고리 목록은 공간을 비우면 400을 반환한다")
    void findCategoriesRejectsInvalidScopeKey() {
        Department dev = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(admin(dev, "admin@ajt.com", "김관리"));
        authenticate(admin);

        assertThatThrownBy(() -> wikiQueryService.findCategories(" "))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.INVALID_SCOPE_KEY);
    }

    @Test
    @DisplayName("Wiki 상세는 접근 가능한 Wiki의 제목·공간·카테고리를 반환한다")
    void getWikiReturnsDetail() {
        // 전체 공개 공간의 Wiki를 사원이 조회하면 상세 정보가 나와야 한다.
        Department dev = departmentRepository.save(new Department("개발부"));
        Member employee = memberRepository.save(employee(dev, "emp@ajt.com", "홍길동", "AJT-2026-0001"));
        wikiScopeRepository.save(WikiScope.all());
        WikiCategory category = wikiCategoryRepository.save(WikiCategory.create("ALL", "휴가 및 근태", null));
        Wiki wiki = saveWiki("ALL", category.id(), "휴가 규정");
        authenticate(employee);

        WikiDetailResponse response = wikiQueryService.getWiki(wiki.id());

        assertThat(response.wikiId()).isEqualTo(String.valueOf(wiki.id()));
        assertThat(response.title()).isEqualTo("휴가 규정");
        assertThat(response.scopeKey()).isEqualTo("ALL");
        assertThat(response.category().name()).isEqualTo("휴가 및 근태");
    }

    @Test
    @DisplayName("Wiki 상세는 들어가 있지 않은 공간의 Wiki를 404로 숨긴다")
    void getWikiHidesInaccessibleWiki() {
        Department dev = departmentRepository.save(new Department("개발부"));
        Member employee = memberRepository.save(employee(dev, "emp@ajt.com", "홍길동", "AJT-2026-0001"));
        WikiScope hrScope = wikiScopeRepository.save(WikiScope.create("인사 평가"));
        Wiki wiki = saveWiki(hrScope.scopeKey(), 1L, "인사 규정");
        authenticate(employee);

        assertThatThrownBy(() -> wikiQueryService.getWiki(wiki.id()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.WIKI_NOT_FOUND);
    }

    @Test
    @DisplayName("Wiki 상세는 존재하지 않는 Wiki를 404로 반환한다")
    void getWikiRejectsUnknownWiki() {
        Department dev = departmentRepository.save(new Department("개발부"));
        Member employee = memberRepository.save(employee(dev, "emp@ajt.com", "홍길동", "AJT-2026-0001"));
        authenticate(employee);

        assertThatThrownBy(() -> wikiQueryService.getWiki(999999L))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.WIKI_NOT_FOUND);
    }

    @Test
    @DisplayName("Wiki 상세는 나를 가리키는 Wiki 도 관련 위키로 함께 보여준다")
    void getWikiIncludesWikisThatPointAtThisOne() {
        // 저장이 반쪽이던 기간에 쌓인 데이터: A 만 B 를 가리킨다.
        // 관계는 무방향이므로(구판 FR-WIKI-010) B 상세를 열어도 A 가 보여야 한다.
        Department dev = departmentRepository.save(new Department("개발부"));
        Member employee = memberRepository.save(employee(dev, "emp@ajt.com", "홍길동", "AJT-2026-0001"));
        wikiScopeRepository.save(WikiScope.all());
        WikiCategory category = wikiCategoryRepository.save(WikiCategory.create("ALL", "휴가 및 근태", null));
        Wiki a = saveWiki("ALL", category.id(), "휴가 규정");
        Wiki b = saveWiki("ALL", category.id(), "근태 관리");
        a.addWikiRef(b.id());
        wikiRepository.save(a);
        authenticate(employee);

        WikiDetailResponse response = wikiQueryService.getWiki(b.id());

        assertThat(response.relatedWikis())
                .extracting(WikiDetailResponse.RelatedWiki::wikiId)
                .containsExactly(String.valueOf(a.id()));
    }

    @Test
    @DisplayName("Wiki 상세는 양쪽에 저장된 관계를 두 번 보여주지 않는다")
    void getWikiDoesNotDuplicateSymmetricRelations() {
        Department dev = departmentRepository.save(new Department("개발부"));
        Member employee = memberRepository.save(employee(dev, "emp@ajt.com", "홍길동", "AJT-2026-0001"));
        wikiScopeRepository.save(WikiScope.all());
        WikiCategory category = wikiCategoryRepository.save(WikiCategory.create("ALL", "휴가 및 근태", null));
        Wiki a = saveWiki("ALL", category.id(), "휴가 규정");
        Wiki b = saveWiki("ALL", category.id(), "근태 관리");
        a.addWikiRef(b.id());
        b.addWikiRef(a.id());
        wikiRepository.save(a);
        wikiRepository.save(b);
        authenticate(employee);

        WikiDetailResponse response = wikiQueryService.getWiki(b.id());

        assertThat(response.relatedWikis())
                .extracting(WikiDetailResponse.RelatedWiki::wikiId)
                .containsExactly(String.valueOf(a.id()));
    }

    @Test
    @DisplayName("Wiki 상세의 관련 목록은 id 순이 아니라 저장된 순서를 지킨다")
    void getWikiKeepsStoredOrderOfWikiRefs() {
        // c, d, e 는 생성 순서상 id 가 오름차순이지만, main 은 e, c, d 순으로 참조를 저장한다.
        // 저장 순서와 id 순이 다르게 골랐으므로, id 순으로 정렬돼도 우연히 통과하지 않는다.
        Department dev = departmentRepository.save(new Department("개발부"));
        Member employee = memberRepository.save(employee(dev, "emp@ajt.com", "홍길동", "AJT-2026-0001"));
        wikiScopeRepository.save(WikiScope.all());
        WikiCategory category = wikiCategoryRepository.save(WikiCategory.create("ALL", "휴가 및 근태", null));
        Wiki main = saveWiki("ALL", category.id(), "휴가 규정");
        Wiki c = saveWiki("ALL", category.id(), "근태 관리");
        Wiki d = saveWiki("ALL", category.id(), "출장 규정");
        Wiki e = saveWiki("ALL", category.id(), "복리후생 안내");
        main.addWikiRef(e.id());
        main.addWikiRef(c.id());
        main.addWikiRef(d.id());
        wikiRepository.save(main);
        authenticate(employee);

        WikiDetailResponse response = wikiQueryService.getWiki(main.id());

        assertThat(response.relatedWikis())
                .extracting(WikiDetailResponse.RelatedWiki::wikiId)
                .containsExactly(
                        String.valueOf(e.id()),
                        String.valueOf(c.id()),
                        String.valueOf(d.id()));
    }

    private Wiki saveWiki(String scopeKey, long categoryId, String title) {
        Wiki wiki = wikiRepository.save(Wiki.create(scopeKey, categoryId, title));
        wiki.assignStoragePath();
        return wiki;
    }

    private void authenticate(Member member) {
        AuthenticatedMember principal = new AuthenticatedMember(member.getId(), member.getEmail(), member.getRole());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }

    private Member admin(Department department, String email, String name) {
        return Member.approved(department, email, name, passwordEncoder.encode("password123!"),
                "AJT-2026-" + Math.abs(email.hashCode() % 10000), Role.SUPER_ADMIN);
    }

    private Department company() {
        return departmentRepository.save(new Department("본사"));
    }

    private WikiScope join(Member member, String name, SpaceRole role) {
        WikiScope space = wikiScopeRepository.save(WikiScope.create(name));
        spaceMemberRepository.saveAndFlush(SpaceMember.of(space.scopeKey(), member.getId(), role));
        return space;
    }

    private Member employee(Department department, String email, String name, String employeeNo) {
        return Member.approvedMember(department, email, name, passwordEncoder.encode("password123!"), employeeNo);
    }
}
