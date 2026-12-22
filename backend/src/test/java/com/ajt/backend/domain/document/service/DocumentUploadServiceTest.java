package com.ajt.backend.domain.document.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.ajt.backend.domain.document.api.DocumentUploadRequest;
import com.ajt.backend.domain.document.api.DocumentUploadResponse;
import com.ajt.backend.domain.document.api.DocumentUploadValidationException;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentCategory;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.DocumentCategoryRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.document.storage.DocumentFileStorage;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.domain.space.TestSpaces;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;

@DisplayName("원본문서 업로드 서비스")
class DocumentUploadServiceTest {

    private final CurrentMemberProvider currentMemberProvider = mock(CurrentMemberProvider.class);
    private final WikiScopeRepository wikiScopeRepository = mock(WikiScopeRepository.class);
    private final DocumentCategoryRepository documentCategoryRepository = mock(DocumentCategoryRepository.class);
    private final DocumentRepository documentRepository = mock(DocumentRepository.class);
    private final DocumentFileStorage fileStorage = mock(DocumentFileStorage.class);
    private final SpaceAccessPolicy spaceAccessPolicy = superAdminScopePolicy();
    private final DocumentUploadService service = new DocumentUploadService(
            currentMemberProvider,
            wikiScopeRepository,
            documentCategoryRepository,
            documentRepository,
            fileStorage,
            spaceAccessPolicy,
            new DocumentDuplicates(documentRepository),
            aiJobRepository(),
            mock(DocumentParseJobLauncher.class)
    );

    /** 저장한 작업을 그대로 돌려준다. 공간 관리자가 올린 자료는 AI 가 바로 읽는다. */
    private static com.ajt.backend.domain.document.repository.AiJobRepository aiJobRepository() {
        var repository = mock(com.ajt.backend.domain.document.repository.AiJobRepository.class);
        given(repository.save(any())).willAnswer(invocation -> invocation.getArgument(0));
        return repository;
    }

    private static SpaceAccessPolicy superAdminScopePolicy() {
        SpaceAccessPolicy policy = mock(SpaceAccessPolicy.class);
        given(policy.resolve(anyLong())).willReturn(TestSpaces.superAdmin());
        return policy;
    }

    @Test
    @DisplayName("들어가 있지 않은 공간에는 올릴 수 없고, 그 공간이 있다는 것도 알리지 않는다")
    void rejectsUploadToUnjoinedSpace() {
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(spaceAccessPolicy.resolve(10L)).willReturn(TestSpaces.managerOf("D2"));

        assertThatThrownBy(() -> service.upload(
                DocumentUploadRequest.of(List.of(markdownFile("a.md")), 7L, "D1")))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.WIKI_SCOPE_NOT_FOUND);
        verify(documentRepository, never()).save(any());
    }

    @Test
    @DisplayName("전체 공개 공간이 아직 없으면 만들면서 올린다")
    void preparesAllScope() throws Exception {
        MockMultipartFile file = markdownFile("a.md");
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentCategoryRepository.findByIdForShare(7L))
                .willReturn(Optional.of(DocumentCategory.create("ALL", "공지사항", null)));
        given(wikiScopeRepository.existsById("ALL")).willReturn(false);
        given(documentRepository.save(any(Document.class))).willAnswer(invocation -> {
            Document document = invocation.getArgument(0);
            assignId(document, 15L);
            return document;
        });
        given(fileStorage.storeOriginal("ALL", 15L, file)).willReturn("ALL/15/original.md");

        assertThat(service.upload(DocumentUploadRequest.of(List.of(file), 7L, "ALL")).scopeKey()).isEqualTo("ALL");
        verify(wikiScopeRepository).save(any(WikiScope.class));
    }

    @Test
    @DisplayName("공간 관리자가 여러 파일을 올리면 문서들을 생성하고 202 응답 데이터를 반환한다")
    void createsDocuments() throws Exception {
        MockMultipartFile first = markdownFile("one.md");
        MockMultipartFile second = markdownFile("two.md");
        DocumentUploadRequest request = DocumentUploadRequest.of(
                List.of(first, second), 7L, "D1-D2"
        );
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentCategoryRepository.findByIdForShare(7L))
                .willReturn(Optional.of(DocumentCategory.create("D1-D2", "인사규정", null)));
        given(documentRepository.save(any(Document.class))).willAnswer(invocation -> {
            Document document = invocation.getArgument(0);
            assignId(document, nextDocumentId++);
            return document;
        });
        given(fileStorage.storeOriginal("D1-D2", 15L, first)).willReturn("D1-D2/15/original.md");
        given(fileStorage.storeOriginal("D1-D2", 16L, second)).willReturn("D1-D2/16/original.md");

        DocumentUploadResponse response = service.upload(request);

        assertThat(response.documentIds()).containsExactly("15", "16");
        assertThat(response.scopeKey()).isEqualTo("D1-D2");
        assertThat(response.status()).isEqualTo("uploaded");
        assertThat(response.createdAt()).isNotNull();
        verify(wikiScopeRepository, never()).save(any(WikiScope.class));
    }

    @Test
    @DisplayName("카테고리·공간 없이 올리면 카테고리 null로 저장해 올린 사람만 보게 한다")
    void uploadsWithoutClassification() throws Exception {
        MockMultipartFile file = markdownFile("one.md");
        DocumentUploadRequest request = DocumentUploadRequest.of(List.of(file), null, null);
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(wikiScopeRepository.existsById("ALL")).willReturn(true);
        given(documentRepository.save(any(Document.class))).willAnswer(invocation -> {
            Document document = invocation.getArgument(0);
            assignId(document, 15L);
            return document;
        });
        given(fileStorage.storeOriginal("ALL", 15L, file)).willReturn("ALL/15/original.md");

        DocumentUploadResponse response = service.upload(request);

        assertThat(response.scopeKey()).isEqualTo("ALL");
        assertThat(response.status()).isEqualTo("uploaded");
        ArgumentCaptor<Document> savedDocuments = ArgumentCaptor.forClass(Document.class);
        verify(documentRepository).save(savedDocuments.capture());
        assertThat(savedDocuments.getValue().documentCategoryId()).isNull();
        assertThat(savedDocuments.getValue().isClassified()).isFalse();
        // 카테고리를 지정하지 않았으므로 카테고리 조회 자체가 없어야 한다.
        verify(documentCategoryRepository, never()).findById(anyLong());
    }

    @Test
    @DisplayName("카테고리만 오고 공간이 없으면 요청을 거부한다")
    void rejectsCategoryWithoutSpace() {
        assertThatThrownBy(() -> DocumentUploadRequest.of(
                List.of(markdownFile("one.md")), 7L, null))
                .isInstanceOf(DocumentUploadValidationException.class);
    }

    @Test
    @DisplayName("카테고리가 다른 공간의 것이면 업로드를 거부한다")
    void rejectsCategoryFromAnotherScope() {
        DocumentUploadRequest request = DocumentUploadRequest.of(
                List.of(markdownFile("one.md")), 7L, "ALL"
        );
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentCategoryRepository.findByIdForShare(7L))
                .willReturn(Optional.of(DocumentCategory.create("D1", "부서규정", null)));

        assertThatThrownBy(() -> service.upload(request))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.INVALID_DOCUMENT_UPLOAD);
    }

    @Test
    @DisplayName("문서 저장이 중간에 실패하면 앞서 저장된 원본 파일을 삭제한다")
    void deletesStoredOriginalFilesWhenSaveFails() throws Exception {
        MockMultipartFile file = markdownFile("one.md");
        MockMultipartFile second = markdownFile("two.md");
        DocumentUploadRequest request = DocumentUploadRequest.of(List.of(file, second), 7L, "ALL");
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(10L));
        given(documentCategoryRepository.findByIdForShare(7L))
                .willReturn(Optional.of(DocumentCategory.create("ALL", "공통규정", null)));
        given(wikiScopeRepository.existsById("ALL")).willReturn(true);
        given(documentRepository.save(any(Document.class)))
                .willAnswer(invocation -> {
                    Document document = invocation.getArgument(0);
                    assignId(document, 15L);
                    return document;
                })
                .willThrow(new RuntimeException("DB failure"));
        given(fileStorage.storeOriginal("ALL", 15L, file)).willReturn("ALL/15/original.md");

        assertThatThrownBy(() -> service.upload(request))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("DB failure");
        verify(fileStorage).delete("ALL/15/original.md");
    }

    private long nextDocumentId = 15L;

    private MockMultipartFile markdownFile(String name) {
        return new MockMultipartFile("files", name, "text/markdown", "# 문서".getBytes());
    }

    private void assignId(Object target, long id) throws ReflectiveOperationException {
        Field idField = target.getClass().getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(target, id);
    }
}
