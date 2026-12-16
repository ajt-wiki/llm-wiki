package com.ajt.backend.domain.document;

import static org.assertj.core.api.Assertions.assertThat;

import com.ajt.backend.domain.document.model.DocumentCategory;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.DocumentCategoryRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.space.TestSpaces;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "ajt.local-data.enabled=false",
        // ensureFor를 직접 호출해 검증하므로 시작 시 자동 생성 러너는 끄고 격리한다.
        "ajt.default-department.enabled=false"
})
@Transactional
@DisplayName("공간의 기본 문서 카테고리 보장")
class DefaultDocumentCategoryEnsurerTest {

    private final DefaultDocumentCategoryEnsurer ensurer;
    private final DocumentCategoryRepository documentCategoryRepository;
    private final WikiScopeRepository wikiScopeRepository;

    @Autowired
    DefaultDocumentCategoryEnsurerTest(
            DefaultDocumentCategoryEnsurer ensurer,
            DocumentCategoryRepository documentCategoryRepository,
            WikiScopeRepository wikiScopeRepository
    ) {
        this.ensurer = ensurer;
        this.documentCategoryRepository = documentCategoryRepository;
        this.wikiScopeRepository = wikiScopeRepository;
    }

    @Test
    @DisplayName("새 공간에 관리자 지시를 포함한 기본 카테고리를 만든다")
    void createsDefaultCategoriesForSpace() {
        WikiScope space = wikiScopeRepository.save(WikiScope.create("신제품 출시"));

        ensurer.ensureFor(space);

        assertThat(names(space))
                .containsExactlyInAnyOrderElementsOf(DefaultDocumentCategoryEnsurer.DEFAULT_CATEGORY_NAMES)
                .contains("관리자 지시");
    }

    @Test
    @DisplayName("이미 있는 공간들에 관리자 지시를 포함한 누락 기본 카테고리만 채운다")
    void fillsMissingDefaultCategoriesForExistingScopes() {
        wikiScopeRepository.save(WikiScope.all());
        wikiScopeRepository.save(TestSpaces.space(2L));
        documentCategoryRepository.save(DocumentCategory.create("ALL", "업무 가이드", null));

        ensurer.ensureForExistingScopes();
        ensurer.ensureForExistingScopes();

        assertThat(wikiScopeRepository.count()).isEqualTo(2L);
        assertThat(documentCategoryRepository.findAllByScopeKeyOrderByNameAsc("ALL"))
                .extracting(DocumentCategory::name)
                .containsExactlyInAnyOrderElementsOf(DefaultDocumentCategoryEnsurer.DEFAULT_CATEGORY_NAMES)
                .contains("관리자 지시");
        assertThat(documentCategoryRepository.findAllByScopeKeyOrderByNameAsc("D2"))
                .extracting(DocumentCategory::name)
                .containsExactlyInAnyOrderElementsOf(DefaultDocumentCategoryEnsurer.DEFAULT_CATEGORY_NAMES)
                .contains("관리자 지시");
    }

    @Test
    @DisplayName("다시 불러도 겹쳐 만들지 않고 빠진 이름만 채운다")
    void onlyFillsMissingNames() {
        WikiScope space = wikiScopeRepository.save(WikiScope.create("신제품 출시"));
        ensurer.ensureFor(space);
        documentCategoryRepository.delete(documentCategoryRepository
                .findAllByScopeKeyOrderByNameAsc(space.scopeKey()).getFirst());

        ensurer.ensureFor(space);
        ensurer.ensureFor(space);

        assertThat(names(space))
                .containsExactlyInAnyOrderElementsOf(DefaultDocumentCategoryEnsurer.DEFAULT_CATEGORY_NAMES);
    }

    private List<String> names(WikiScope space) {
        return documentCategoryRepository.findAllByScopeKeyOrderByNameAsc(space.scopeKey()).stream()
                .map(DocumentCategory::name)
                .toList();
    }
}
