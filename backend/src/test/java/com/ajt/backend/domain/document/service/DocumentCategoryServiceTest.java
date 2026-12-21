package com.ajt.backend.domain.document.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.ajt.backend.domain.department.Department;
import com.ajt.backend.domain.department.DepartmentRepository;
import com.ajt.backend.domain.document.api.DocumentCategoryCreateRequest;
import com.ajt.backend.domain.document.api.DocumentCategoryResponse;
import com.ajt.backend.domain.document.api.DocumentCategoryUpdateRequest;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentCategory;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.DocumentCategoryRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.member.Role;
import com.ajt.backend.domain.space.SpaceMember;
import com.ajt.backend.domain.space.SpaceMemberRepository;
import com.ajt.backend.domain.space.SpaceRole;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "ajt.local-data.enabled=false"
})
@Transactional
@DisplayName("문서 카테고리 서비스")
class DocumentCategoryServiceTest {

    private final DocumentCategoryService documentCategoryService;
    private final DocumentCategoryRepository documentCategoryRepository;
    private final DocumentRepository documentRepository;
    private final WikiScopeRepository wikiScopeRepository;
    private final SpaceMemberRepository spaceMemberRepository;
    private final MemberRepository memberRepository;
    private final DepartmentRepository departmentRepository;

    private Member superAdmin;
    private Member manager;
    private Member outsider;
    private String managed;   // manager 가 관리하는 공간
    private String joined;    // manager 가 구성원으로만 들어간 공간
    private String hidden;    // 아무도 들어가지 않은 공간

    @Autowired
    DocumentCategoryServiceTest(
            DocumentCategoryService documentCategoryService,
            DocumentCategoryRepository documentCategoryRepository,
            DocumentRepository documentRepository,
            WikiScopeRepository wikiScopeRepository,
            SpaceMemberRepository spaceMemberRepository,
            MemberRepository memberRepository,
            DepartmentRepository departmentRepository
    ) {
        this.documentCategoryService = documentCategoryService;
        this.documentCategoryRepository = documentCategoryRepository;
        this.documentRepository = documentRepository;
        this.wikiScopeRepository = wikiScopeRepository;
        this.spaceMemberRepository = spaceMemberRepository;
        this.memberRepository = memberRepository;
        this.departmentRepository = departmentRepository;
    }

    @BeforeEach
    void seed() {
        Department home = departmentRepository.save(new Department("본사"));
        superAdmin = memberRepository.save(Member.approved(
                home, "super@ajt.com", "최고관리자", "hash", "AJT-2026-9999", Role.SUPER_ADMIN));
        manager = memberRepository.save(Member.approvedMember(
                home, "mgr@ajt.com", "공간 관리자", "hash", "AJT-2026-0002"));
        outsider = memberRepository.save(Member.approvedMember(
                home, "employee@ajt.com", "사원", "hash", "AJT-2026-0001"));
        wikiScopeRepository.save(WikiScope.all());
        managed = wikiScopeRepository.save(WikiScope.create("개발")).scopeKey();
        joined = wikiScopeRepository.save(WikiScope.create("기획")).scopeKey();
        hidden = wikiScopeRepository.save(WikiScope.create("인사 평가")).scopeKey();
        spaceMemberRepository.save(SpaceMember.of(managed, manager.getId(), SpaceRole.MANAGER));
        spaceMemberRepository.saveAndFlush(SpaceMember.of(joined, manager.getId(), SpaceRole.MEMBER));
    }

    @Test
    @DisplayName("목록은 그 공간의 카테고리만 이름순으로 반환한다")
    void findCategoriesReturnsScopeCategoriesByName() {
        documentCategoryRepository.save(DocumentCategory.create(joined, "휴가", null));
        documentCategoryRepository.save(DocumentCategory.create(joined, "근태", null));
        documentCategoryRepository.save(DocumentCategory.create("ALL", "공통", null));

        assertThat(documentCategoryService.findCategories(auth(manager), joined).items())
                .extracting(DocumentCategoryResponse::name)
                .containsExactly("근태", "휴가");
    }

    @Test
    @DisplayName("들어가 있지 않은 공간과 없는 공간은 똑같이 404 다 — 최고관리자도 같다")
    void hidesUnjoinedSpace() {
        for (String scopeKey : List.of(hidden, "S없는공간")) {
            assertError(ErrorCode.WIKI_SCOPE_NOT_FOUND,
                    () -> documentCategoryService.findCategories(auth(manager), scopeKey));
            assertError(ErrorCode.WIKI_SCOPE_NOT_FOUND,
                    () -> documentCategoryService.findCategories(auth(superAdmin), scopeKey));
            assertError(ErrorCode.WIKI_SCOPE_NOT_FOUND, () -> documentCategoryService.createCategory(
                    auth(superAdmin), new DocumentCategoryCreateRequest(scopeKey, "규정", null)));
        }
    }

    @Test
    @DisplayName("scopeKey 없이 조회하면 전체 공개와 들어가 있는 공간의 카테고리를 받는다")
    void findAccessibleCategoriesCoversReadableSpaces() {
        for (String scopeKey : List.of("ALL", managed, joined, hidden)) {
            documentCategoryRepository.save(DocumentCategory.create(scopeKey, "규정", null));
        }

        assertThat(documentCategoryService.findAccessibleCategories(auth(manager)).items())
                .extracting(DocumentCategoryResponse::scopeKey)
                .containsExactlyInAnyOrder("ALL", managed, joined);
        assertThat(documentCategoryService.findAccessibleCategories(auth(outsider)).items())
                .extracting(DocumentCategoryResponse::scopeKey)
                .containsExactly("ALL");
    }

    @Test
    @DisplayName("공간 관리자는 관리하는 공간의 카테고리를 만들고 고치고 지운다")
    void managerMaintainsCategories() {
        DocumentCategoryResponse created = documentCategoryService.createCategory(
                auth(manager), new DocumentCategoryCreateRequest(managed, " 개발 규정 ", null));
        long id = documentCategoryRepository.findAllByScopeKeyOrderByNameAsc(managed).getFirst().id();
        DocumentCategoryUpdateRequest request = new DocumentCategoryUpdateRequest();
        request.setName("개발 규정 v2");

        assertThat(created.name()).isEqualTo("개발 규정");
        assertThat(documentCategoryService.updateCategory(auth(manager), id, request).name())
                .isEqualTo("개발 규정 v2");
        documentCategoryService.deleteCategory(auth(manager), id);
        assertThat(documentCategoryRepository.existsById(id)).isFalse();
    }

    @Test
    @DisplayName("볼 수만 있는 공간은 403, 볼 수 없는 공간의 카테고리는 404 로 막는다")
    void rejectsCategoryChangesOutsideManagedSpace() {
        long readable = documentCategoryRepository.save(DocumentCategory.create(joined, "기획", null)).id();
        long invisible = documentCategoryRepository.save(DocumentCategory.create(hidden, "평가", null)).id();

        for (String scopeKey : List.of("ALL", joined)) {
            assertError(ErrorCode.FORBIDDEN, () -> documentCategoryService.createCategory(
                    auth(manager), new DocumentCategoryCreateRequest(scopeKey, "규정", null)));
        }
        assertError(ErrorCode.FORBIDDEN, () -> documentCategoryService.deleteCategory(auth(manager), readable));
        assertError(ErrorCode.DOCUMENT_CATEGORY_NOT_FOUND,
                () -> documentCategoryService.deleteCategory(auth(manager), invisible));
        assertError(ErrorCode.DOCUMENT_CATEGORY_NOT_FOUND, () -> documentCategoryService.updateCategory(
                auth(manager), invisible, new DocumentCategoryUpdateRequest()));
    }

    @Test
    @DisplayName("생성은 같은 Wiki 공간의 중복 카테고리명을 거절한다")
    void createCategoryRejectsDuplicateName() {
        documentCategoryRepository.save(DocumentCategory.create("ALL", "공통 규정", null));

        assertThatThrownBy(() -> documentCategoryService.createCategory(
                auth(superAdmin),
                new DocumentCategoryCreateRequest("ALL", "공통 규정", null)
        ))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.DOCUMENT_CATEGORY_NAME_DUPLICATED);
    }

    @Test
    @DisplayName("수정은 이름과 설명을 바꾼다")
    void updateCategoryChangesNameAndDescription() {
        DocumentCategory category = documentCategoryRepository.save(DocumentCategory.create("ALL", "기존", "기존 설명"));
        DocumentCategoryUpdateRequest request = new DocumentCategoryUpdateRequest();
        request.setName("변경");
        request.setDescription("변경 설명");

        DocumentCategoryResponse response = documentCategoryService.updateCategory(auth(superAdmin), category.id(), request);

        assertThat(response.name()).isEqualTo("변경");
        assertThat(response.description()).isEqualTo("변경 설명");
    }

    @Test
    @DisplayName("목록은 카테고리마다 문서 수를 준다 — 지울 수 있는지와 같게 모든 문서를 센다")
    void listCountsDocumentsLikeDeleteRule() {
        DocumentCategory rules = documentCategoryRepository.save(DocumentCategory.create(managed, "규정", null));
        DocumentCategory empty = documentCategoryRepository.save(DocumentCategory.create(managed, "빈 칸", null));
        // 화면이 문서 목록 앞쪽 100개로 세면 101번째부터는 빠져 「0개」로 보이고 지우기가 409 로 실패했다.
        for (int index = 0; index < 101; index++) {
            documentRepository.save(Document.uploaded(manager.getId(), rules.id(), managed,
                    "rule-" + index + ".pdf", "original/rule-" + index + ".pdf", "application/pdf", 100L).approveOnUpload());
        }

        assertThat(documentCategoryService.findCategories(auth(manager), managed).items())
                .extracting(DocumentCategoryResponse::name, DocumentCategoryResponse::documentCount)
                .containsExactly(tuple("규정", 101L), tuple("빈 칸", 0L));
        assertThat(documentCategoryService.findAccessibleCategories(auth(manager)).items())
                .filteredOn(item -> item.scopeKey().equals(managed))
                .extracting(DocumentCategoryResponse::categoryId, DocumentCategoryResponse::documentCount)
                .containsExactlyInAnyOrder(
                        tuple(String.valueOf(rules.id()), 101L), tuple(String.valueOf(empty.id()), 0L));
    }

    @Test
    @DisplayName("삭제는 문서가 사용 중인 카테고리를 409 예외로 거절한다")
    void deleteCategoryRejectsCategoryInUse() {
        DocumentCategory category = documentCategoryRepository.save(DocumentCategory.create("ALL", "공통", null));
        documentRepository.save(Document.uploaded(
                superAdmin.getId(), category.id(), "ALL", "rule.pdf", "original/rule.pdf", "application/pdf", 100L).approveOnUpload());

        assertThatThrownBy(() -> documentCategoryService.deleteCategory(auth(superAdmin), category.id()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.DOCUMENT_CATEGORY_IN_USE);
    }

    @Test
    @DisplayName("삭제는 사용하지 않는 카테고리를 제거한다")
    void deleteCategoryDeletesUnusedCategory() {
        DocumentCategory category = documentCategoryRepository.save(DocumentCategory.create("ALL", "공통", null));

        documentCategoryService.deleteCategory(auth(superAdmin), category.id());

        assertThat(documentCategoryRepository.existsById(category.id())).isFalse();
    }

    @Test
    @DisplayName("「관리자 지시」 분류는 AI 고치기가 쓰므로 이름을 바꾸거나 지울 수 없고, 설명은 고칠 수 있다")
    void keepsAdminInstructionCategory() {
        // 이름을 바꾸거나 지우면 다시 시작할 때까지 그 공간의 AI 고치기가 모두 「찾을 수 없음」으로 실패했다.
        long id = documentCategoryRepository.save(DocumentCategory.create(managed, "관리자 지시", null)).id();
        DocumentCategoryUpdateRequest rename = new DocumentCategoryUpdateRequest();
        rename.setName("지시 기록");
        DocumentCategoryUpdateRequest describe = new DocumentCategoryUpdateRequest();
        describe.setName("관리자 지시");
        describe.setDescription("AI로 위키를 고친 지시");

        assertThatThrownBy(() -> documentCategoryService.updateCategory(auth(manager), id, rename))
                .isInstanceOfSatisfying(BusinessException.class, exception -> {
                    assertThat(exception.errorCode()).isEqualTo(ErrorCode.DOCUMENT_CATEGORY_RESERVED);
                    assertThat(exception.getMessage()).contains("관리자 지시");
                });
        assertError(ErrorCode.DOCUMENT_CATEGORY_RESERVED,
                () -> documentCategoryService.deleteCategory(auth(manager), id));
        assertThat(documentCategoryService.updateCategory(auth(manager), id, describe).description())
                .isEqualTo("AI로 위키를 고친 지시");
        assertThat(documentCategoryRepository.findById(id).orElseThrow().name()).isEqualTo("관리자 지시");
    }

    private static AuthenticatedMember auth(Member member) {
        return new AuthenticatedMember(member.getId(), member.getEmail(), member.getRole());
    }

    private static void assertError(ErrorCode code, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                exception -> assertThat(exception.errorCode()).isEqualTo(code));
    }
}
