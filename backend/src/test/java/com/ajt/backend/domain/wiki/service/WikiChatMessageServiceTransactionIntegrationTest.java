package com.ajt.backend.domain.wiki.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.ajt.backend.domain.document.model.DocumentCategory;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.DocumentCategoryRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.document.service.CurrentMember;
import com.ajt.backend.domain.document.service.CurrentMemberProvider;
import com.ajt.backend.domain.document.storage.DocumentFileStorage;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.domain.space.TestSpaces;
import com.ajt.backend.domain.wiki.api.WikiChatMessageListResponse;
import com.ajt.backend.domain.wiki.api.WikiChatMessageResponse;
import com.ajt.backend.domain.wiki.api.WikiChatReplyResponse;
import com.ajt.backend.domain.wiki.model.Wiki;
import com.ajt.backend.domain.wiki.model.WikiCategory;
import com.ajt.backend.domain.wiki.model.WikiChatMessage;
import com.ajt.backend.domain.wiki.repository.WikiCategoryRepository;
import com.ajt.backend.domain.wiki.repository.WikiChatMessageRepository;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import com.ajt.backend.domain.wiki.storage.WikiFileMutation;
import com.ajt.backend.domain.wiki.storage.WikiFileStorage;
import com.ajt.backend.global.ai.capability.WikiCapabilityService;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.ai.client.AiClientException;
import com.ajt.backend.global.ai.client.AiClientFailureType;
import com.ajt.backend.global.ai.client.WikiEditRequest;
import com.ajt.backend.global.ai.client.WikiEditResponse;
import com.ajt.backend.global.ai.client.WikiTransformationResponse.Evidence;
import com.ajt.backend.global.ai.client.WikiTransformationResponse.RelationChange;
import com.ajt.backend.global.ai.client.WikiTransformationResponse.WikiChange;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import com.ajt.backend.global.error.FieldErrorResponse;
import java.time.Duration;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * 관리자 지시 문서의 REQUIRES_NEW 커밋과 바깥 채팅 트랜잭션의 1차 캐시를 함께 검증합니다.
 * Mockito 단위 테스트로는 바깥 Wiki가 stale 상태가 되는 실제 JPA 동작을 재현할 수 없습니다.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:admin_instruction_chat_tx;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.open-in-view=false",
        "ajt.local-data.enabled=false"
})
@DisplayName("Wiki 관리자 대화 트랜잭션 통합테스트")
class WikiChatMessageServiceTransactionIntegrationTest {

    private static final long ADMIN_ID = 10L;
    private static final String SCOPE_KEY = "ALL";

    @Autowired
    private WikiChatMessageService service;
    @Autowired
    private WikiRepository wikiRepository;
    @Autowired
    private WikiCategoryRepository wikiCategoryRepository;
    @Autowired
    private WikiChatMessageRepository wikiChatMessageRepository;
    @Autowired
    private DocumentRepository documentRepository;
    @Autowired
    private DocumentCategoryRepository documentCategoryRepository;
    @Autowired
    private WikiScopeRepository wikiScopeRepository;

    @MockitoBean
    private CurrentMemberProvider currentMemberProvider;
    @MockitoBean
    private SpaceAccessPolicy spaceAccessPolicy;
    @MockitoBean
    private AiClient aiClient;
    @MockitoBean
    private WikiCapabilityService wikiCapabilityService;
    @MockitoBean
    private DocumentFileStorage documentFileStorage;
    @MockitoBean
    private WikiFileStorage wikiFileStorage;

    private Wiki sourceWiki;
    private Wiki targetWiki;

    @BeforeEach
    void setUp() throws Exception {
        wikiChatMessageRepository.deleteAll();
        documentRepository.deleteAll();
        wikiRepository.deleteAll();
        wikiCategoryRepository.deleteAll();
        documentCategoryRepository.deleteAll();
        wikiScopeRepository.deleteAll();

        wikiScopeRepository.saveAndFlush(WikiScope.all());
        documentCategoryRepository.saveAndFlush(DocumentCategory.create(SCOPE_KEY, "관리자 지시", null));
        WikiCategory wikiCategory = wikiCategoryRepository.saveAndFlush(
                WikiCategory.create(SCOPE_KEY, "휴가 및 근태", null));
        sourceWiki = persistWiki(wikiCategory.id(), "휴가 규정");
        targetWiki = persistWiki(wikiCategory.id(), "근태 관리");

        given(currentMemberProvider.currentMember())
                .willReturn(new CurrentMember(ADMIN_ID));
        given(spaceAccessPolicy.resolve(ADMIN_ID)).willReturn(TestSpaces.superAdmin());
        given(wikiCapabilityService.issue(eq(SCOPE_KEY), anyLong(), any(Duration.class)))
                .willReturn("capability");
        given(documentFileStorage.storeSynthesizedOriginal(eq(SCOPE_KEY), anyLong(), anyString()))
                .willAnswer(invocation -> sourcePath(invocation.getArgument(1), "original.md"));
        given(documentFileStorage.storeParsedMarkdown(eq(SCOPE_KEY), anyLong(), anyString()))
                .willAnswer(invocation -> sourcePath(invocation.getArgument(1), "parsed.md"));

        WikiFileMutation fileMutation = mock(WikiFileMutation.class);
        given(wikiFileStorage.beginMutation()).willReturn(fileMutation);
        given(wikiFileStorage.readIndex(SCOPE_KEY)).willReturn("");
    }

    @Test
    @DisplayName("아무 변경도 없으면 선제 연결한 관리자 지시 문서를 근거에서 회수한다(S15P11B106-303)")
    void withdrawsCommittedDocumentReferenceForNoChangeReply() {
        // 옛 정책은 무변경에도 연결을 유지했다. 실사용(2026-08-06)에서 거부된 잡담 지시가
        // 위키의 근거 문서 목록·관계 그래프에 남는 것이 확인돼 정책을 뒤집었다.
        // 문서 행 자체는 스펙(2026-08-04)대로 보존한다 — 회수 대상은 연결(refs)뿐이다.
        given(aiClient.editWiki(any(WikiEditRequest.class))).willReturn(noChangeResponse());

        WikiChatReplyResponse response = service.sendChatMessage(sourceWiki.id(), "이미 반영됐는지 확인해줘.");

        long instructionDocumentId = onlyInstructionDocumentId();
        assertThat(response.updatedWiki().evidenceDocuments()).isEmpty();
        assertThat(wikiRepository.findById(sourceWiki.id()).orElseThrow().documentRefs()).isEmpty();
        assertThat(documentRepository.findById(instructionDocumentId).orElseThrow().documentWikiRefs())
                .isEmpty();
    }

    @Test
    @DisplayName("관계만 바꾸어 stale Wiki가 dirty 되어도 관리자 지시 문서 연결을 덮어쓰지 않는다")
    void keepsCommittedDocumentReferenceForRelationOnlyReply() {
        given(aiClient.editWiki(any(WikiEditRequest.class))).willReturn(new WikiEditResponse(
                "관계를 연결했습니다.",
                List.of(),
                List.of(),
                List.of(new RelationChange(
                        "add",
                        String.valueOf(sourceWiki.id()),
                        String.valueOf(targetWiki.id())
                )),
                List.of()
        ));

        service.sendChatMessage(sourceWiki.id(), "근태 관리 위키와 연결해줘.");

        long instructionDocumentId = onlyInstructionDocumentId();
        Wiki stored = wikiRepository.findById(sourceWiki.id()).orElseThrow();
        assertThat(stored.documentRefs()).containsExactly(instructionDocumentId);
        assertThat(stored.wikiRefs()).containsExactly(targetWiki.id());
    }

    @Test
    @DisplayName("AI가 고치지 못하면 미리 만든 관리자 지시 자료와 위키 연결을 지우고 파일도 지운다")
    void discardsInstructionDocumentWhenAiFails() throws Exception {
        // 예전에는 지시 자료가 먼저 커밋된 채 남아, 승인된 자료로 모든 구성원의 자료 목록과
        // 위키의 근거 목록에 보였다. 아무것도 고치지 못한 지시가 근거가 되면 안 된다.
        given(aiClient.editWiki(any(WikiEditRequest.class))).willThrow(new AiClientException(
                AiClientFailureType.SERVER_ERROR, 500, "WIKI_EDIT_FAILED", "Wiki 수정에 실패했습니다.",
                List.<FieldErrorResponse>of(), null));

        assertThatThrownBy(() -> service.sendChatMessage(sourceWiki.id(), "휴가 일수를 4일로 바꿔줘."))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.WIKI_EDIT_FAILED);

        assertInstructionDiscarded();
    }

    @Test
    @DisplayName("AI 답을 반영하다 거절해도 관리자 지시 자료와 위키 연결을 지운다")
    void discardsInstructionDocumentWhenPublishRejects() throws Exception {
        // 지시 자료를 근거로 달지 않은 변경은 반영 단계에서 거절된다. 이때도 자료가 남으면 안 된다.
        given(aiClient.editWiki(any(WikiEditRequest.class))).willReturn(new WikiEditResponse(
                "고쳤습니다.",
                List.of(),
                List.of(new WikiChange("update", String.valueOf(sourceWiki.id()), null,
                        String.valueOf(sourceWiki.wikiCategoryId()), sourceWiki.wikiPath(), "휴가 규정",
                        "# 휴가 규정\n4일", List.of(new Evidence("999", "[^1]", "다른 자료", "4일")))),
                List.of(),
                List.of()));

        assertThatThrownBy(() -> service.sendChatMessage(sourceWiki.id(), "휴가 일수를 4일로 바꿔줘."))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.WIKI_EDIT_FAILED);

        assertInstructionDiscarded();
    }

    @Test
    @DisplayName("AI에게는 대화를 통째로 보내지 않고 최근 10개만 시간순으로 보낸다")
    void sendsOnlyRecentChatHistoryToAi() {
        // 예전에는 공간의 대화를 처음부터 모두 보냈다. 오래 쓴 공간은 고칠 때마다 AI 요청이 커지기만 했다.
        IntStream.rangeClosed(1, 25).forEach(number -> wikiChatMessageRepository.save(
                WikiChatMessage.fromAdmin(sourceWiki, ADMIN_ID, "지시 " + number)));
        given(aiClient.editWiki(any(WikiEditRequest.class))).willReturn(noChangeResponse());

        service.sendChatMessage(sourceWiki.id(), "이번 지시");

        ArgumentCaptor<WikiEditRequest> request = ArgumentCaptor.forClass(WikiEditRequest.class);
        verify(aiClient).editWiki(request.capture());
        assertThat(request.getValue().chatHistory())
                .extracting(WikiEditRequest.ChatMessage::content)
                .containsExactlyElementsOf(IntStream.rangeClosed(16, 25).mapToObj(number -> "지시 " + number).toList());
    }

    @Test
    @DisplayName("같은 공간의 다른 위키에서 나눈 말은 어느 위키 이야기인지 붙여 보낸다")
    void labelsHistoryAboutOtherWikis() {
        wikiChatMessageRepository.save(WikiChatMessage.fromAdmin(targetWiki, ADMIN_ID, "표로 정리해줘."));
        wikiChatMessageRepository.save(WikiChatMessage.fromAgent(sourceWiki, "정리했습니다."));
        given(aiClient.editWiki(any(WikiEditRequest.class))).willReturn(noChangeResponse());

        service.sendChatMessage(sourceWiki.id(), "여기도 그렇게 해줘.");

        ArgumentCaptor<WikiEditRequest> request = ArgumentCaptor.forClass(WikiEditRequest.class);
        verify(aiClient).editWiki(request.capture());
        assertThat(request.getValue().chatHistory())
                .extracting(WikiEditRequest.ChatMessage::content)
                .containsExactly("(「근태 관리」 위키에서) 표로 정리해줘.", "정리했습니다.");
    }

    @Test
    @DisplayName("대화는 최근 것부터 쪽으로 나눠 주고, 한 쪽 안에서는 시간순이다")
    void pagesChatMessagesNewestFirst() {
        IntStream.rangeClosed(1, 25).forEach(number -> wikiChatMessageRepository.save(
                WikiChatMessage.fromAdmin(number % 2 == 0 ? sourceWiki : targetWiki, ADMIN_ID, "말 " + number)));

        WikiChatMessageListResponse newest = service.getChatMessages(sourceWiki.id(), 1, 20);
        WikiChatMessageListResponse older = service.getChatMessages(sourceWiki.id(), 2, 20);

        assertThat(newest.items()).extracting(WikiChatMessageResponse::content)
                .containsExactlyElementsOf(IntStream.rangeClosed(6, 25).mapToObj(number -> "말 " + number).toList());
        assertThat(older.items()).extracting(WikiChatMessageResponse::content)
                .containsExactly("말 1", "말 2", "말 3", "말 4", "말 5");
        assertThat(newest.totalCount()).isEqualTo(25);
        assertThat(newest.totalPages()).isEqualTo(2);
        assertThat(older.page()).isEqualTo(2);
    }

    private void assertInstructionDiscarded() throws Exception {
        ArgumentCaptor<Long> documentId = ArgumentCaptor.forClass(Long.class);
        verify(documentFileStorage).storeSynthesizedOriginal(eq(SCOPE_KEY), documentId.capture(), anyString());
        assertThat(documentRepository.findAll()).isEmpty();
        assertThat(wikiRepository.findById(sourceWiki.id()).orElseThrow().documentRefs()).isEmpty();
        verify(documentFileStorage).delete(sourcePath(documentId.getValue(), "original.md"));
        verify(documentFileStorage).delete(sourcePath(documentId.getValue(), "parsed.md"));
    }

    private Wiki persistWiki(long categoryId, String title) {
        Wiki wiki = wikiRepository.saveAndFlush(Wiki.create(SCOPE_KEY, categoryId, title));
        wiki.assignStoragePath();
        return wikiRepository.saveAndFlush(wiki);
    }

    private long onlyInstructionDocumentId() {
        assertThat(documentRepository.findAll()).hasSize(1);
        return documentRepository.findAll().get(0).id();
    }

    private static WikiEditResponse noChangeResponse() {
        return new WikiEditResponse("변경할 내용이 없습니다.", List.of(), List.of(), List.of(), List.of());
    }

    private static String sourcePath(long documentId, String fileName) {
        return "wiki/ALL/sources/" + documentId + "/" + fileName;
    }
}
