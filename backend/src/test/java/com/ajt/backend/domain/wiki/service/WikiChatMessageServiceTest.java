package com.ajt.backend.domain.wiki.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.ajt.backend.domain.document.model.AiJobStatus;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.document.service.CurrentMember;
import com.ajt.backend.domain.document.service.CurrentMemberProvider;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.domain.space.TestSpaces;
import com.ajt.backend.domain.wiki.api.WikiChatMessageListResponse;
import com.ajt.backend.domain.wiki.api.WikiChatReplyResponse;
import com.ajt.backend.domain.wiki.model.Wiki;
import com.ajt.backend.domain.wiki.model.WikiCategory;
import com.ajt.backend.domain.wiki.model.WikiChatMessage;
import com.ajt.backend.domain.wiki.repository.WikiCategoryRepository;
import com.ajt.backend.domain.wiki.repository.WikiChatMessageRepository;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import com.ajt.backend.domain.wiki.storage.WikiFileStorage;
import com.ajt.backend.global.ai.capability.WikiCapabilityService;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.ai.client.AiClientException;
import com.ajt.backend.global.ai.client.AiClientFailureType;
import com.ajt.backend.global.ai.client.WikiEditRequest;
import com.ajt.backend.global.ai.client.WikiEditResponse;
import com.ajt.backend.global.ai.client.WikiTransformationResponse.Evidence;
import com.ajt.backend.global.ai.client.WikiTransformationResponse.WikiChange;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import com.ajt.backend.global.error.FieldErrorResponse;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.mockito.ArgumentCaptor;

@DisplayName("Wiki 관리자 대화 서비스")
class WikiChatMessageServiceTest {

    private static final String SCOPE_KEY = "ALL";
    private static final long ADMIN_ID = 10L;

    private final CurrentMemberProvider currentMemberProvider = mock(CurrentMemberProvider.class);
    private final AdminInstructionDocumentService adminInstructionDocumentService =
            mock(AdminInstructionDocumentService.class);
    private final WikiRepository wikiRepository = mock(WikiRepository.class);
    private final WikiCategoryRepository wikiCategoryRepository = mock(WikiCategoryRepository.class);
    private final WikiChatMessageRepository wikiChatMessageRepository = mock(WikiChatMessageRepository.class);
    private final WikiFileStorage wikiFileStorage = mock(WikiFileStorage.class);
    private final DocumentRepository documentRepository = mock(DocumentRepository.class);
    private final AiJobRepository aiJobRepository = mock(AiJobRepository.class);
    private final AiClient aiClient = mock(AiClient.class);
    private final WikiTransformationApplier applier = mock(WikiTransformationApplier.class);
    private final WikiScopeRepository wikiScopeRepository = mock(WikiScopeRepository.class);
    private final WikiCapabilityService wikiCapabilityService = mock(WikiCapabilityService.class);
    private final SpaceAccessPolicy spaceAccessPolicy = superAdminScopePolicy();
    private final WikiChatMessageService service = new WikiChatMessageService(
            currentMemberProvider,
            adminInstructionDocumentService,
            wikiRepository,
            wikiChatMessageRepository,
            documentRepository,
            aiJobRepository,
            aiClient,
            applier,
            wikiScopeRepository,
            wikiCapabilityService,
            spaceAccessPolicy,
            new WikiDetailAssembler(wikiRepository, wikiCategoryRepository, wikiFileStorage, documentRepository),
            mock(org.springframework.transaction.PlatformTransactionManager.class)
    );

    // 기존 테스트의 관리자는 전체 접근(최고관리자)으로 취급해 기존 동작을 유지한다(S15P11B106-199).
    private static SpaceAccessPolicy superAdminScopePolicy() {
        SpaceAccessPolicy policy = mock(SpaceAccessPolicy.class);
        given(policy.resolve(anyLong())).willReturn(TestSpaces.superAdmin());
        return policy;
    }

    private final AtomicLong nextMessageId = new AtomicLong(1L);

    @BeforeEach
    void setUp() {
        given(adminInstructionDocumentService.create(anyLong(), anyString(), anyLong(), anyString())).willReturn(817L);
        given(wikiScopeRepository.findById(SCOPE_KEY)).willReturn(Optional.of(WikiScope.all()));
        given(wikiScopeRepository.findCurrentVersionForUpdate(SCOPE_KEY)).willReturn(Optional.of(0L));
        given(wikiCapabilityService.issue(eq(SCOPE_KEY), eq(0L), any(Duration.class))).willReturn("capability");
        given(wikiChatMessageRepository.save(any(WikiChatMessage.class))).willAnswer(invocation -> {
            WikiChatMessage message = invocation.getArgument(0);
            assign(message, "id", nextMessageId.getAndIncrement());
            assign(message, "createdAt", java.time.Instant.parse("2026-07-29T09:00:00Z"));
            return message;
        });
    }

    @Test
    @DisplayName("관리자 지시를 FastAPI에 보내고 변경을 반영한 뒤 두 메시지를 저장한다")
    void sendsChatMessage() throws Exception {
        Wiki wiki = wiki(101L, 9L, "휴가 규정", List.of(15L), List.of(108L));
        Wiki related = wiki(108L, 9L, "근태 관리", List.of(), List.of());
        adminLoggedIn();
        given(wikiRepository.findById(101L)).willReturn(Optional.of(wiki));
        given(wikiFileStorage.readWikiMarkdown("wiki/ALL/pages/101.md")).willReturn("# 휴가 규정\n본문");
        given(wikiRepository.findAllByScopeKey(SCOPE_KEY)).willReturn(List.of(wiki, related));
        given(wikiChatMessageRepository.findRecentConversation(eq(SCOPE_KEY), any(Pageable.class)))
                .willReturn(List.of(existingAgentMessage(wiki, "이전 응답입니다.")));
        given(documentRepository.findAllById(List.of(15L, 817L))).willReturn(List.of(
                document(15L, "취업규칙.pdf"),
                document(817L, "관리자지시-20260805-1600-w101.md")
        ));
        given(aiJobRepository.existsByScopeKeyAndStatusIn(anyString(), anyCollection())).willReturn(false);
        given(wikiCategoryRepository.findById(9L)).willReturn(Optional.of(category(9L, "휴가 및 근태")));
        given(aiClient.editWiki(any(WikiEditRequest.class))).willReturn(new WikiEditResponse(
                "중복된 연차 항목을 정리했습니다.",
                List.of(),
                List.of(updateChange("817")),
                List.of(),
                List.of()
        ));

        WikiChatReplyResponse response = service.sendChatMessage(101L, "중복된 휴가 규정을 하나로 정리해줘.");

        assertThat(response.adminMessage().senderType()).isEqualTo("admin");
        assertThat(response.adminMessage().content()).isEqualTo("중복된 휴가 규정을 하나로 정리해줘.");
        assertThat(response.agentMessage().senderType()).isEqualTo("agent");
        assertThat(response.agentMessage().content()).isEqualTo("중복된 연차 항목을 정리했습니다.");
        assertThat(response.updatedWiki().wikiId()).isEqualTo("101");
        assertThat(response.updatedWiki().title()).isEqualTo("휴가 규정");
        assertThat(response.updatedWiki().contentMarkdown()).isEqualTo("# 휴가 규정\n본문");
        assertThat(response.updatedWiki().category().wikiCategoryId()).isEqualTo("9");
        assertThat(response.updatedWiki().category().name()).isEqualTo("휴가 및 근태");
        assertThat(response.updatedWiki().scopeKey()).isEqualTo(SCOPE_KEY);
        assertThat(response.updatedWiki().evidenceDocuments()).satisfiesExactly(
                document -> {
                    assertThat(document.documentId()).isEqualTo("15");
                    assertThat(document.originalFileName()).isEqualTo("취업규칙.pdf");
                    assertThat(document.downloadUrl()).isEqualTo("/api/v1/documents/15/file");
                },
                document -> {
                    assertThat(document.documentId()).isEqualTo("817");
                    assertThat(document.originalFileName()).isEqualTo("관리자지시-20260805-1600-w101.md");
                    assertThat(document.downloadUrl()).isEqualTo("/api/v1/documents/817/file");
                }
        );
        assertThat(response.updatedWiki().relatedWikis()).singleElement().satisfies(relatedWiki -> {
            assertThat(relatedWiki.wikiId()).isEqualTo("108");
            assertThat(relatedWiki.title()).isEqualTo("근태 관리");
        });
        assertThat(response.adminMessage().wikiId()).isEqualTo("101");
        assertThat(response.adminMessage().wikiTitle()).isEqualTo("휴가 규정");
        assertThat(response.agentMessage().wikiId()).isEqualTo("101");
        assertThat(response.agentMessage().wikiTitle()).isEqualTo("휴가 규정");
        verify(applier).apply(eq(SCOPE_KEY), any(WikiEditResponse.class));
        verify(adminInstructionDocumentService, never()).discard(anyLong());
    }

    @Test
    @DisplayName("에이전트가 실제로 고친 위키가 보고 있던 위키와 다르면 그 위키로 메시지를 연결한다(S15P11B106-243)")
    void linksAgentMessageToActuallyAffectedWiki() throws Exception {
        Wiki wiki = wiki(101L, 9L, "휴가 규정", List.of(), List.of());
        Wiki affected = wiki(108L, 9L, "근태 관리", List.of(), List.of());
        adminLoggedIn();
        given(wikiRepository.findById(101L)).willReturn(Optional.of(wiki));
        given(wikiRepository.findById(108L)).willReturn(Optional.of(affected));
        given(wikiFileStorage.readWikiMarkdown("wiki/ALL/pages/101.md")).willReturn("# 휴가 규정");
        given(wikiRepository.findAllByScopeKey(SCOPE_KEY)).willReturn(List.of(wiki));
        given(aiJobRepository.existsByScopeKeyAndStatusIn(anyString(), anyCollection())).willReturn(false);
        given(wikiCategoryRepository.findById(9L)).willReturn(Optional.of(category(9L, "휴가 및 근태")));
        given(aiClient.editWiki(any(WikiEditRequest.class))).willReturn(new WikiEditResponse(
                "근태 관리 위키를 정리했습니다.",
                List.of(),
                List.of(),
                List.of(),
                List.of()
        ));
        given(applier.apply(eq(SCOPE_KEY), any(WikiEditResponse.class))).willReturn(List.of(108L));

        WikiChatReplyResponse response = service.sendChatMessage(101L, "근태 관리 위키를 정리해줘.");

        assertThat(response.adminMessage().wikiId()).isEqualTo("101");
        assertThat(response.agentMessage().wikiId()).isEqualTo("108");
        assertThat(response.agentMessage().wikiTitle()).isEqualTo("근태 관리");
    }

    @Test
    @DisplayName("FastAPI 요청에 기존 대화, 조회 권한, 관리자 지시 문서 ID를 계약대로 담는다")
    void buildsEditRequest() throws Exception {
        Wiki wiki = wiki(101L, 9L, "휴가 규정", List.of(15L), List.of());
        adminLoggedIn();
        given(wikiRepository.findById(101L)).willReturn(Optional.of(wiki));
        given(wikiFileStorage.readWikiMarkdown("wiki/ALL/pages/101.md")).willReturn("# 휴가 규정\n본문");
        given(wikiRepository.findAllByScopeKey(SCOPE_KEY)).willReturn(List.of(wiki));
        given(wikiChatMessageRepository.findRecentConversation(eq(SCOPE_KEY), any(Pageable.class)))
                .willReturn(List.of(existingAgentMessage(wiki, "이전 응답입니다.")));
        given(documentRepository.findAllById(List.of(15L))).willReturn(List.of(document(15L, "취업규칙.pdf")));
        given(aiJobRepository.existsByScopeKeyAndStatusIn(anyString(), anyCollection())).willReturn(false);
        given(aiClient.editWiki(any(WikiEditRequest.class)))
                .willReturn(new WikiEditResponse("반영했습니다.", List.of(), List.of(), List.of(), List.of()));

        service.sendChatMessage(101L, "중복 규정을 정리해줘.");

        verify(adminInstructionDocumentService).create(101L, "ALL", ADMIN_ID, "중복 규정을 정리해줘.");
        ArgumentCaptor<WikiEditRequest> captor = ArgumentCaptor.forClass(WikiEditRequest.class);
        verify(aiClient).editWiki(captor.capture());
        WikiEditRequest request = captor.getValue();
        assertThat(request.wikiId()).isEqualTo("101");
        assertThat(request.scopeKey()).isEqualTo(SCOPE_KEY);
        assertThat(request.instruction()).isEqualTo("중복 규정을 정리해줘.");
        assertThat(request.wikiCapability()).isEqualTo("capability");
        assertThat(request.scopeVersion()).isZero();
        assertThat(request.adminInstructionDocumentId()).isEqualTo("817");
        assertThat(request.chatHistory()).singleElement().satisfies(message -> {
            assertThat(message.senderType()).isEqualTo("agent");
            assertThat(message.content()).isEqualTo("이전 응답입니다.");
        });
    }

    @Test
    @DisplayName("같은 공간에 끝나지 않은 AI 작업이 있으면 409로 거절한다")
    void rejectsWhenJobInProgress() throws Exception {
        Wiki wiki = wiki(101L, 9L, "휴가 규정", List.of(), List.of());
        adminLoggedIn();
        given(wikiRepository.findById(101L)).willReturn(Optional.of(wiki));
        given(wikiFileStorage.readWikiMarkdown("wiki/ALL/pages/101.md")).willReturn("# 휴가 규정");
        given(aiJobRepository.existsByScopeKeyAndStatusIn(
                SCOPE_KEY,
                List.of(AiJobStatus.WAITING, AiJobStatus.PROCESSING)
        )).willReturn(true);

        assertThatThrownBy(() -> service.sendChatMessage(101L, "정리해줘."))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> {
                    assertThat(((BusinessException) error).errorCode()).isEqualTo(ErrorCode.WIKI_EDIT_IN_PROGRESS);
                    // 관리자가 무엇을 기다려야 하는지 알 수 있게 쉬운 말로 알린다.
                    assertThat(error.getMessage()).isEqualTo("이 공간에 올린 자료를 위키로 정리하는 중입니다. 끝난 뒤에 다시 해 주세요.");
                });
        verify(aiClient, never()).editWiki(any(WikiEditRequest.class));
    }

    @Test
    @DisplayName("AI가 고치는 사이에 공간의 위키가 바뀌었으면 쉬운 말로 다시 보내 달라고 한다")
    void explainsWhenWikiChangedMeanwhile() throws Exception {
        Wiki wiki = wiki(101L, 9L, "휴가 규정", List.of(), List.of());
        adminLoggedIn();
        given(wikiRepository.findById(101L)).willReturn(Optional.of(wiki));
        given(aiJobRepository.existsByScopeKeyAndStatusIn(anyString(), anyCollection())).willReturn(false);
        // AI 에 보낼 때는 0이었는데, 반영하려고 잠글 때는 다른 사람이 고쳐 1이 됐다.
        given(wikiScopeRepository.findCurrentVersionForUpdate(SCOPE_KEY)).willReturn(Optional.of(1L));
        given(aiClient.editWiki(any(WikiEditRequest.class))).willReturn(new WikiEditResponse(
                "고쳤습니다.", List.of(), List.of(updateChange("817")), List.of(), List.of()));

        assertThatThrownBy(() -> service.sendChatMessage(101L, "정리해줘."))
                .isInstanceOf(BusinessException.class)
                .satisfies(error -> {
                    assertThat(((BusinessException) error).errorCode()).isEqualTo(ErrorCode.RESOURCE_CONFLICT);
                    assertThat(error.getMessage())
                            .isEqualTo("고치는 사이에 이 공간의 위키가 바뀌었습니다. 바뀐 내용을 보고 다시 보내 주세요.");
                });
        verify(applier, never()).apply(anyString(), any(WikiEditResponse.class));
    }

    @Test
    @DisplayName("내용이 비어 있으면 400으로 거절한다")
    void rejectsBlankContent() throws Exception {
        Wiki wiki = wiki(101L, 9L, "휴가 규정", List.of(), List.of());
        adminLoggedIn();
        given(wikiRepository.findById(101L)).willReturn(Optional.of(wiki));

        assertThatThrownBy(() -> service.sendChatMessage(101L, "   "))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.EMPTY_CHAT_CONTENT);
        verify(aiClient, never()).editWiki(any(WikiEditRequest.class));
    }

    @Test
    @DisplayName("존재하지 않는 Wiki는 404로 거절한다")
    void rejectsUnknownWiki() {
        adminLoggedIn();
        given(wikiRepository.findById(999L)).willReturn(Optional.empty());

        assertThatThrownBy(() -> service.sendChatMessage(999L, "정리해줘."))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.WIKI_NOT_FOUND);
        assertThatThrownBy(() -> service.getChatMessages(999L, null, null))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.WIKI_NOT_FOUND);
    }

    @Test
    @DisplayName("공간 구성원은 위키 채팅을 쓸 수 없고, 들어가 있지 않은 사람에게는 위키가 없는 것으로 보인다")
    void onlySpaceManagerUsesChat() throws Exception {
        Wiki wiki = Wiki.create("D1", 9L, "휴가 규정");
        assign(wiki, "id", 101L);
        given(wikiRepository.findById(101L)).willReturn(Optional.of(wiki));
        given(currentMemberProvider.currentMember()).willReturn(new CurrentMember(20L));

        given(spaceAccessPolicy.resolve(20L)).willReturn(TestSpaces.memberOf("D1"));
        assertThatThrownBy(() -> service.sendChatMessage(101L, "정리해줘."))
                .extracting("errorCode").isEqualTo(ErrorCode.FORBIDDEN);
        assertThatThrownBy(() -> service.getChatMessages(101L, null, null))
                .extracting("errorCode").isEqualTo(ErrorCode.FORBIDDEN);

        given(spaceAccessPolicy.resolve(20L)).willReturn(TestSpaces.managerOf("D2"));
        assertThatThrownBy(() -> service.sendChatMessage(101L, "정리해줘."))
                .extracting("errorCode").isEqualTo(ErrorCode.WIKI_NOT_FOUND);
        assertThatThrownBy(() -> service.getChatMessages(101L, null, null))
                .extracting("errorCode").isEqualTo(ErrorCode.WIKI_NOT_FOUND);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("FastAPI 수정 호출이 실패하면 대화를 저장하지 않고, 이유를 로그에 남긴다")
    void doesNotSaveMessagesWhenEditFails(CapturedOutput output) throws Exception {
        Wiki wiki = wiki(101L, 9L, "휴가 규정", List.of(), List.of());
        adminLoggedIn();
        given(wikiRepository.findById(101L)).willReturn(Optional.of(wiki));
        given(wikiFileStorage.readWikiMarkdown("wiki/ALL/pages/101.md")).willReturn("# 휴가 규정");
        given(wikiRepository.findAllByScopeKey(SCOPE_KEY)).willReturn(List.of(wiki));
        given(aiJobRepository.existsByScopeKeyAndStatusIn(anyString(), anyCollection())).willReturn(false);
        given(aiClient.editWiki(any(WikiEditRequest.class))).willThrow(new AiClientException(
                AiClientFailureType.SERVER_ERROR,
                500,
                "WIKI_EDIT_FAILED",
                "검증에 실패했습니다 — 각주가 가리키는 원본문서가 없다",
                List.<FieldErrorResponse>of(),
                null,
                "lint_failed"
        ));

        assertThatThrownBy(() -> service.sendChatMessage(101L, "정리해줘."))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.WIKI_EDIT_FAILED);
        verify(adminInstructionDocumentService).create(101L, "ALL", ADMIN_ID, "정리해줘.");
        verify(adminInstructionDocumentService).discard(817L);
        verify(wikiChatMessageRepository, never()).save(any(WikiChatMessage.class));
        verify(applier, never()).apply(anyString(), any(WikiEditResponse.class));
        // 화면에는 「수정에 실패했습니다」만 나가므로 이유는 로그에서 찾는다.
        assertThat(output).contains("lint_failed", "각주가 가리키는 원본문서가 없다");
    }

    @Test
    @DisplayName("관리자 지시 문서를 근거로 인용하지 않은 Wiki 변경은 반영하거나 저장하지 않는다")
    void rejectsWikiChangeWithoutAdminInstructionEvidence() throws Exception {
        Wiki wiki = wiki(101L, 9L, "휴가 규정", List.of(), List.of());
        adminLoggedIn();
        given(wikiRepository.findById(101L)).willReturn(Optional.of(wiki));
        given(wikiRepository.findAllByScopeKey(SCOPE_KEY)).willReturn(List.of(wiki));
        given(aiJobRepository.existsByScopeKeyAndStatusIn(anyString(), anyCollection())).willReturn(false);
        given(aiClient.editWiki(any(WikiEditRequest.class))).willReturn(new WikiEditResponse(
                "정리했습니다.",
                List.of(),
                List.of(updateChange("15")),
                List.of(),
                List.of()
        ));

        assertThatThrownBy(() -> service.sendChatMessage(101L, "중복 규정을 정리해줘."))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.WIKI_EDIT_FAILED);
        verify(wikiChatMessageRepository, never()).save(any(WikiChatMessage.class));
        verify(applier, never()).apply(anyString(), any(WikiEditResponse.class));
    }

    @Test
    @DisplayName("AI 서버 연결 실패는 503(AI_SERVER_UNAVAILABLE)으로 내린다")
    void mapsAiConnectionFailureToServiceUnavailable() throws Exception {
        Wiki wiki = wiki(101L, 9L, "휴가 규정", List.of(), List.of());
        adminLoggedIn();
        given(wikiRepository.findById(101L)).willReturn(Optional.of(wiki));
        given(wikiFileStorage.readWikiMarkdown("wiki/ALL/pages/101.md")).willReturn("# 휴가 규정");
        given(wikiRepository.findAllByScopeKey(SCOPE_KEY)).willReturn(List.of(wiki));
        given(aiJobRepository.existsByScopeKeyAndStatusIn(anyString(), anyCollection())).willReturn(false);
        given(aiClient.editWiki(any(WikiEditRequest.class))).willThrow(new AiClientException(
                AiClientFailureType.CONNECTION_FAILED,
                null,
                null,
                "FastAPI에 연결하지 못했습니다.",
                List.<FieldErrorResponse>of(),
                null
        ));

        assertThatThrownBy(() -> service.sendChatMessage(101L, "정리해줘."))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.AI_SERVER_UNAVAILABLE);
        verify(wikiChatMessageRepository, never()).save(any(WikiChatMessage.class));
        verify(applier, never()).apply(anyString(), any(WikiEditResponse.class));
    }

    @Test
    @DisplayName("대화를 오래된 순서로 조회한다")
    void getsChatMessages() throws Exception {
        Wiki wiki = wiki(101L, 9L, "휴가 규정", List.of(), List.of());
        adminLoggedIn();
        given(wikiRepository.findById(101L)).willReturn(Optional.of(wiki));
        WikiChatMessage admin = WikiChatMessage.fromAdmin(wiki, 10L, "정리해줘.");
        assign(admin, "id", 1L);
        assign(admin, "createdAt", java.time.Instant.parse("2026-07-29T09:00:00Z"));
        WikiChatMessage agent = existingAgentMessage(wiki, "반영했습니다.");
        given(wikiRepository.findAllByScopeKey(SCOPE_KEY)).willReturn(List.of(wiki));
        // 저장소는 최근 것부터 준다. 화면에는 한 쪽 안에서 시간순으로 나간다.
        given(wikiChatMessageRepository.findConversation(eq(SCOPE_KEY), any(Pageable.class)))
                .willReturn(new PageImpl<>(List.of(agent, admin), PageRequest.of(0, 30), 2));

        WikiChatMessageListResponse response = service.getChatMessages(101L, null, null);

        assertThat(response.items())
                .extracting(item -> item.messageId() + ":" + item.senderType())
                .containsExactly("1:admin", "2:agent");
    }

    @Test
    @DisplayName("같은 scope의 다른 위키에서 나눈 대화도 함께 조회한다(S15P11B106-220)")
    void getsChatMessagesAcrossWikisInSameScope() throws Exception {
        Wiki wiki = wiki(101L, 9L, "휴가 규정", List.of(), List.of());
        Wiki otherWikiInScope = wiki(108L, 9L, "근태 관리", List.of(), List.of());
        adminLoggedIn();
        given(wikiRepository.findById(101L)).willReturn(Optional.of(wiki));
        WikiChatMessage aboutOtherWiki = WikiChatMessage.fromAdmin(otherWikiInScope, 10L, "근태 페이지도 정리해줘.");
        assign(aboutOtherWiki, "id", 1L);
        assign(aboutOtherWiki, "createdAt", java.time.Instant.parse("2026-07-29T09:00:00Z"));
        WikiChatMessage aboutThisWiki = existingAgentMessage(wiki, "휴가 페이지를 반영했습니다.");
        given(wikiRepository.findAllByScopeKey(SCOPE_KEY)).willReturn(List.of(wiki, otherWikiInScope));
        given(wikiChatMessageRepository.findConversation(eq(SCOPE_KEY), any(Pageable.class)))
                .willReturn(new PageImpl<>(List.of(aboutThisWiki, aboutOtherWiki), PageRequest.of(0, 30), 2));

        WikiChatMessageListResponse response = service.getChatMessages(101L, null, null);

        assertThat(response.items())
                .extracting(item -> item.messageId() + ":" + item.senderType())
                .containsExactly("1:admin", "2:agent");
    }

    private void adminLoggedIn() {
        given(currentMemberProvider.currentMember())
                .willReturn(new CurrentMember(ADMIN_ID));
    }

    @Test
    @DisplayName("지시가 아무 변경으로도 이어지지 않으면 선제 연결한 지시 문서를 근거에서 회수한다(S15P11B106-303)")
    void withdrawsInstructionEvidenceWhenNothingChanged() throws Exception {
        // 실사용 재현(2026-08-06): "나 똥마려워" 지시를 에이전트가 거부했는데, 하이드레이션용으로
        // 선제 연결된 지시 문서(58)가 위키 11 의 근거 문서 목록·관계 그래프에 그대로 남았다.
        Wiki wiki = wiki(101L, 9L, "휴가 규정", List.of(15L), List.of());
        adminLoggedIn();
        given(wikiRepository.findById(101L)).willReturn(Optional.of(wiki));
        given(wikiFileStorage.readWikiMarkdown("wiki/ALL/pages/101.md")).willReturn("# 휴가 규정\n본문");
        given(wikiRepository.findAllByScopeKey(SCOPE_KEY)).willReturn(List.of(wiki));
        given(documentRepository.findAllById(List.of(15L)))
                .willReturn(List.of(document(15L, "취업규칙.pdf")));
        given(aiJobRepository.existsByScopeKeyAndStatusIn(anyString(), anyCollection())).willReturn(false);
        given(wikiCategoryRepository.findById(9L)).willReturn(Optional.of(category(9L, "휴가 및 근태")));
        // create()(REQUIRES_NEW) 가 커밋해 둔 상태를 흉내 낸다 — 역참조가 대화 위키를 가리킨다.
        Document instructionDocument = document(817L, "관리자지시-20260806-2210-w101.md");
        instructionDocument.completeProcessing(List.of(101L));
        given(documentRepository.findById(817L)).willReturn(Optional.of(instructionDocument));
        given(aiClient.editWiki(any(WikiEditRequest.class))).willReturn(new WikiEditResponse(
                "요청하신 내용은 위키 수정과 관련이 없어 반영하지 않았습니다.",
                List.of(),
                List.of(),
                List.of(),
                List.of()
        ));

        WikiChatReplyResponse response = service.sendChatMessage(101L, "나 똥마려워");

        // 위키의 근거 목록과 응답의 근거 문서에 지시 문서가 없어야 한다.
        assertThat(wiki.documentRefs()).containsExactly(15L);
        assertThat(response.updatedWiki().evidenceDocuments())
                .extracting(doc -> doc.documentId())
                .containsExactly("15");
        // 문서 상세의 「연결 Wiki」도 사실과 맞아야 한다 — 아무것도 반영하지 않았다.
        assertThat(instructionDocument.documentWikiRefs()).isEmpty();
    }

    @Test
    @DisplayName("변경이 반영됐으면 지시 문서 연결을 회수하지 않는다(S15P11B106-303)")
    void keepsInstructionEvidenceWhenChangesApplied() throws Exception {
        Wiki wiki = wiki(101L, 9L, "휴가 규정", List.of(15L), List.of());
        adminLoggedIn();
        given(wikiRepository.findById(101L)).willReturn(Optional.of(wiki));
        given(wikiFileStorage.readWikiMarkdown("wiki/ALL/pages/101.md")).willReturn("# 휴가 규정\n본문");
        given(wikiRepository.findAllByScopeKey(SCOPE_KEY)).willReturn(List.of(wiki));
        given(documentRepository.findAllById(List.of(15L, 817L))).willReturn(List.of(
                document(15L, "취업규칙.pdf"),
                document(817L, "관리자지시-20260806-2210-w101.md")
        ));
        given(aiJobRepository.existsByScopeKeyAndStatusIn(anyString(), anyCollection())).willReturn(false);
        given(wikiCategoryRepository.findById(9L)).willReturn(Optional.of(category(9L, "휴가 및 근태")));
        given(aiClient.editWiki(any(WikiEditRequest.class))).willReturn(new WikiEditResponse(
                "중복된 연차 항목을 정리했습니다.",
                List.of(),
                List.of(updateChange("817")),
                List.of(),
                List.of()
        ));

        WikiChatReplyResponse response = service.sendChatMessage(101L, "중복된 휴가 규정을 하나로 정리해줘.");

        assertThat(wiki.documentRefs()).containsExactly(15L, 817L);
        assertThat(response.updatedWiki().evidenceDocuments())
                .extracting(doc -> doc.documentId())
                .containsExactly("15", "817");
    }

    private WikiChange updateChange(String documentId) {
        return new WikiChange(
                "update",
                "101",
                null,
                "9",
                "wiki/ALL/pages/101.md",
                "휴가 규정",
                "# 휴가 규정\n정리된 본문",
                List.of(new Evidence(documentId, "[^1]", "관리자 지시", "중복 규정을 정리해줘."))
        );
    }

    private WikiChatMessage existingAgentMessage(Wiki wiki, String content) throws Exception {
        WikiChatMessage message = WikiChatMessage.fromAgent(wiki, content);
        assign(message, "id", 2L);
        assign(message, "createdAt", java.time.Instant.parse("2026-07-29T09:00:30Z"));
        return message;
    }

    private Document document(long id, String fileName) throws Exception {
        Document document = Document.uploaded(
                10L,
                7L,
                SCOPE_KEY,
                fileName,
                "wiki/ALL/sources/%d/original.pdf".formatted(id),
                "application/pdf",
                1024L
        ).approveOnUpload();
        assign(document, "id", id);
        document.startParsing();
        document.completeParsing("wiki/ALL/sources/%d/parsed.md".formatted(id));
        return document;
    }

    private Wiki wiki(long id, long categoryId, String title, List<Long> documentRefs, List<Long> wikiRefs)
            throws Exception {
        Wiki wiki = Wiki.create(SCOPE_KEY, categoryId, title);
        assign(wiki, "id", id);
        wiki.assignStoragePath();
        wiki.addDocumentRefs(documentRefs);
        wikiRefs.forEach(wiki::addWikiRef);
        return wiki;
    }

    private WikiCategory category(long id, String name) throws Exception {
        WikiCategory category = WikiCategory.create(SCOPE_KEY, name, null);
        assign(category, "id", id);
        return category;
    }

    private void assign(Object target, String fieldName, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }
}
