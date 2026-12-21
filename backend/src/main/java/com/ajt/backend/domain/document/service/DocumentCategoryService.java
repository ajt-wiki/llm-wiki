package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.document.api.DocumentCategoryCreateRequest;
import com.ajt.backend.domain.document.api.DocumentCategoryListResponse;
import com.ajt.backend.domain.document.api.DocumentCategoryResponse;
import com.ajt.backend.domain.document.api.DocumentCategoryUpdateRequest;
import com.ajt.backend.domain.document.model.DocumentCategory;
import com.ajt.backend.domain.document.repository.DocumentCategoryRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.space.SpaceAccess;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class DocumentCategoryService {

    private final DocumentCategoryRepository documentCategoryRepository;
    private final DocumentRepository documentRepository;
    private final WikiScopeRepository wikiScopeRepository;
    private final SpaceAccessPolicy spaceAccessPolicy;

    /**
     * CAT-01 문서 카테고리 목록 조회 기능입니다.
     * 같은 Wiki 공간(scopeKey)에 속한 카테고리만 이름순으로 보여줍니다.
     */
    @Transactional(readOnly = true)
    public DocumentCategoryListResponse findCategories(AuthenticatedMember loginMember, String scopeKey) {
        String normalizedScopeKey = normalizeScopeKey(scopeKey);
        requireExistingScope(normalizedScopeKey);
        requireReadableScope(loginMember, normalizedScopeKey);

        return withDocumentCounts(documentCategoryRepository.findAllByScopeKeyOrderByNameAsc(normalizedScopeKey));
    }

    /**
     * CAT-01b 볼 수 있는 모든 공간의 문서 카테고리입니다(S15P11B106-290).
     * 응답 항목에 scopeKey가 있어 화면이 공간별로 묶는다.
     */
    @Transactional(readOnly = true)
    public DocumentCategoryListResponse findAccessibleCategories(AuthenticatedMember loginMember) {
        return withDocumentCounts(documentCategoryRepository.findAllByScopeKeyIn(
                access(loginMember).readableScopeKeys(), Sort.by("scopeKey", "name")));
    }

    /** 카테고리마다 문서 수를 한 번에 세어 붙입니다. 지울 수 있는지와 같은 기준이다. */
    private DocumentCategoryListResponse withDocumentCounts(List<DocumentCategory> categories) {
        if (categories.isEmpty()) {
            return DocumentCategoryListResponse.from(categories, Map.of());
        }
        Map<Long, Long> documentCounts = documentCategoryRepository
                .countDocumentsByCategory(categories.stream().map(DocumentCategory::id).toList()).stream()
                .collect(Collectors.toMap(
                        DocumentCategoryRepository.DocumentCount::getCategoryId,
                        DocumentCategoryRepository.DocumentCount::getDocumentCount));
        return DocumentCategoryListResponse.from(categories, documentCounts);
    }

    /**
     * CAT-02 문서 카테고리 생성 기능입니다.
     * 공간 관리자가 같은 공간 안에서 중복되지 않는 이름으로 카테고리를 만듭니다.
     */
    @Transactional
    public DocumentCategoryResponse createCategory(
            AuthenticatedMember loginMember,
            DocumentCategoryCreateRequest request
    ) {
        String scopeKey = normalizeScopeKey(request.scopeKey());
        requireManageableScope(loginMember, scopeKey, ErrorCode.WIKI_SCOPE_NOT_FOUND);
        String name = normalizeName(request.name());
        validateDuplicateName(scopeKey, name);

        DocumentCategory category = DocumentCategory.create(scopeKey, name, request.description());
        return DocumentCategoryResponse.from(documentCategoryRepository.save(category), 0L);
    }

    /**
     * CAT-03 문서 카테고리 수정 기능입니다.
     * 이름은 보낸 경우에만 바꾸고, 설명은 null을 보내면 비우는 값으로 처리합니다.
     * 「관리자 지시」 카테고리는 AI 고치기가 이름으로 찾으므로 이름을 바꾸지 못한다.
     */
    @Transactional
    public DocumentCategoryResponse updateCategory(
            AuthenticatedMember loginMember,
            Long categoryId,
            DocumentCategoryUpdateRequest request
    ) {
        DocumentCategory category = findCategory(categoryId);
        requireManageableScope(loginMember, category.scopeKey(), ErrorCode.DOCUMENT_CATEGORY_NOT_FOUND);

        if (request.name() != null) {
            String name = normalizeName(request.name());
            if (category.isAdminInstruction() && !name.equals(category.name())) {
                throw new BusinessException(ErrorCode.DOCUMENT_CATEGORY_RESERVED);
            }
            validateDuplicateName(category.scopeKey(), name, category.id());
            category.changeName(name);
        }
        if (request.descriptionPresent()) {
            category.changeDescription(request.description());
        }
        return withDocumentCounts(List.of(category)).items().getFirst();
    }

    /**
     * CAT-04 문서 카테고리 삭제 기능입니다.
     * 이미 문서가 사용 중인 카테고리는 문서 분류가 깨지지 않도록 삭제하지 않습니다.
     * 「관리자 지시」 카테고리도 AI 고치기가 쓰므로 지우지 못한다.
     */
    @Transactional
    public void deleteCategory(AuthenticatedMember loginMember, Long categoryId) {
        // 쓰기 잠금으로 잡아, 이 카테고리에 자료를 올리는 중이면 끝나길 기다렸다가 그 자료까지 보고 판단한다.
        DocumentCategory category = documentCategoryRepository.findByIdForUpdate(categoryId)
                .orElseThrow(() -> new BusinessException(ErrorCode.DOCUMENT_CATEGORY_NOT_FOUND));
        requireManageableScope(loginMember, category.scopeKey(), ErrorCode.DOCUMENT_CATEGORY_NOT_FOUND);
        if (category.isAdminInstruction()) {
            throw new BusinessException(ErrorCode.DOCUMENT_CATEGORY_RESERVED);
        }
        if (documentRepository.existsByDocumentCategoryIdAndDeletedAtIsNull(category.id())) {
            throw new BusinessException(ErrorCode.DOCUMENT_CATEGORY_IN_USE);
        }
        // 지운 자료만 남았으면 그 자료를 되살릴 자리가 없어지므로 지금은 지우지 않는다. 30일이 지나면 저절로 풀린다.
        if (documentRepository.existsByDocumentCategoryId(category.id())) {
            throw new BusinessException(ErrorCode.DOCUMENT_CATEGORY_IN_USE,
                    "「지운 자료」에 이 카테고리의 자료가 남아 있습니다. 그 자료를 완전히 지우거나 30일이 지난 뒤에 지울 수 있습니다.");
        }
        documentCategoryRepository.delete(category);
    }

    private DocumentCategory findCategory(Long categoryId) {
        return documentCategoryRepository.findById(categoryId)
                .orElseThrow(() -> new BusinessException(ErrorCode.DOCUMENT_CATEGORY_NOT_FOUND));
    }

    private SpaceAccess access(AuthenticatedMember loginMember) {
        if (loginMember == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        return spaceAccessPolicy.resolve(loginMember.memberId());
    }

    /** 들어가지 않은 공간은 있는지조차 알리지 않습니다. */
    private void requireReadableScope(AuthenticatedMember loginMember, String scopeKey) {
        if (!access(loginMember).canRead(scopeKey)) {
            throw new BusinessException(ErrorCode.WIKI_SCOPE_NOT_FOUND);
        }
    }

    /** 공간 관리자만 카테고리를 바꿉니다. 볼 수도 없는 공간이면 {@code hiddenCode} 로 숨깁니다. */
    private void requireManageableScope(AuthenticatedMember loginMember, String scopeKey, ErrorCode hiddenCode) {
        SpaceAccess access = access(loginMember);
        if (!access.canManage(scopeKey)) {
            throw new BusinessException(access.canRead(scopeKey) ? ErrorCode.FORBIDDEN : hiddenCode);
        }
    }

    private String normalizeScopeKey(String scopeKey) {
        if (scopeKey == null || scopeKey.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "scopeKey를 입력해주세요.");
        }
        return scopeKey.trim();
    }

    private String normalizeName(String name) {
        if (name == null || name.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "카테고리명을 입력해주세요.");
        }
        return name.trim();
    }

    private void requireExistingScope(String scopeKey) {
        if (!wikiScopeRepository.existsById(scopeKey)) {
            throw new BusinessException(ErrorCode.WIKI_SCOPE_NOT_FOUND);
        }
    }

    private void validateDuplicateName(String scopeKey, String name) {
        if (documentCategoryRepository.existsByScopeKeyAndName(scopeKey, name)) {
            throw new BusinessException(ErrorCode.DOCUMENT_CATEGORY_NAME_DUPLICATED);
        }
    }

    private void validateDuplicateName(String scopeKey, String name, Long categoryId) {
        if (documentCategoryRepository.existsByScopeKeyAndNameAndIdNot(scopeKey, name, categoryId)) {
            throw new BusinessException(ErrorCode.DOCUMENT_CATEGORY_NAME_DUPLICATED);
        }
    }
}
