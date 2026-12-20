package com.ajt.backend.domain.wiki.service;

import com.ajt.backend.domain.document.model.AiJobStatus;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.document.service.CurrentMember;
import com.ajt.backend.domain.document.service.CurrentMemberProvider;
import com.ajt.backend.domain.space.SpaceAccess;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.domain.wiki.api.WikiChatMessageListResponse;
import com.ajt.backend.domain.wiki.api.WikiChatMessageResponse;
import com.ajt.backend.domain.wiki.api.WikiChatReplyResponse;
import com.ajt.backend.domain.wiki.api.WikiDetailResponse;
import com.ajt.backend.domain.wiki.model.Wiki;
import com.ajt.backend.domain.wiki.model.WikiChatMessage;
import com.ajt.backend.domain.wiki.repository.WikiCategoryRepository;
import com.ajt.backend.domain.wiki.repository.WikiChatMessageRepository;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import com.ajt.backend.domain.wiki.storage.WikiFileStorage;
import com.ajt.backend.global.ai.capability.WikiCapabilityService;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.ai.client.AiClientException;
import com.ajt.backend.global.ai.client.WikiEditRequest;
import com.ajt.backend.global.ai.client.WikiEditResponse;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 관리자가 Wiki 상세 화면에서 AI 에이전트에게 수정을 지시하는 흐름입니다.
 *
 * <p>지시를 FastAPI {@code POST /internal/v1/wiki-edits}로 보내고, 돌아온 변경안을 Spring Boot가 검증해
 * 별도 승인 없이 현재 Wiki에 반영합니다. 관리자 지시와 에이전트 응답은 각각 대화로 저장합니다.
 *
 * <p>수정(S15P11B106-176): <b>본문을 밀어 보내지 않는다.</b> 수정 대상 Wiki 본문과 근거 원본문서를
 * 싣던 것을 걷어냈다 — 에이전트가 Wiki 조회 API로 직접 읽는다. 이 서비스가 보내는 것은 대상 ID·지시·
 * 최근 대화, <b>조회 권한</b>(허가값·범위 버전), 관리자 지시 원본문서 ID뿐이다.
 */
@Service
public class WikiChatMessageService {

    private static final Logger log = LoggerFactory.getLogger(WikiChatMessageService.class);
    private static final List<AiJobStatus> UNFINISHED_JOB_STATUSES =
            List.of(AiJobStatus.WAITING, AiJobStatus.PROCESSING);
    private static final int AI_CHAT_HISTORY_SIZE = 10;
    private static final int DEFAULT_CHAT_PAGE_SIZE = 30;
    private static final int MAX_CHAT_PAGE_SIZE = 100;
    // 같은 시각에 저장된 두 말(지시와 응답)은 먼저 저장한 쪽이 먼저다.
    private static final Sort NEWEST_FIRST = Sort.by(Sort.Direction.DESC, "createdAt", "id");

    private final CurrentMemberProvider currentMemberProvider;
    private final AdminInstructionDocumentService adminInstructionDocumentService;
    private final WikiRepository wikiRepository;
    private final WikiCategoryRepository wikiCategoryRepository;
    private final WikiChatMessageRepository wikiChatMessageRepository;
    private final WikiFileStorage wikiFileStorage;
    private final DocumentRepository documentRepository;
    private final AiJobRepository aiJobRepository;
    private final AiClient aiClient;
    private final WikiTransformationApplier applier;
    private final WikiScopeRepository wikiScopeRepository;
    private final WikiCapabilityService wikiCapabilityService;
    private final SpaceAccessPolicy spaceAccessPolicy;
    private final TransactionTemplate transaction;

    public WikiChatMessageService(
            CurrentMemberProvider currentMemberProvider,
            AdminInstructionDocumentService adminInstructionDocumentService,
            WikiRepository wikiRepository,
            WikiCategoryRepository wikiCategoryRepository,
            WikiChatMessageRepository wikiChatMessageRepository,
            WikiFileStorage wikiFileStorage,
            DocumentRepository documentRepository,
            AiJobRepository aiJobRepository,
            AiClient aiClient,
            WikiTransformationApplier applier,
            WikiScopeRepository wikiScopeRepository,
            WikiCapabilityService wikiCapabilityService,
            SpaceAccessPolicy spaceAccessPolicy,
            PlatformTransactionManager transactionManager
    ) {
        this.currentMemberProvider = currentMemberProvider;
        this.adminInstructionDocumentService = adminInstructionDocumentService;
        this.wikiRepository = wikiRepository;
        this.wikiCategoryRepository = wikiCategoryRepository;
        this.wikiChatMessageRepository = wikiChatMessageRepository;
        this.wikiFileStorage = wikiFileStorage;
        this.documentRepository = documentRepository;
        this.aiJobRepository = aiJobRepository;
        this.aiClient = aiClient;
        this.applier = applier;
        this.wikiScopeRepository = wikiScopeRepository;
        this.wikiCapabilityService = wikiCapabilityService;
        this.spaceAccessPolicy = spaceAccessPolicy;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /**
     * 공간의 대화를 최근 것부터 쪽으로 나눠 돌려줍니다. 1쪽이 가장 최근이고, 한 쪽 안에서는 시간순이다.
     * 같은 공간의 다른 위키에서 나눈 대화도 이어진다(S15P11B106-220).
     */
    @Transactional(readOnly = true)
    public WikiChatMessageListResponse getChatMessages(long wikiId, Integer page, Integer size) {
        CurrentMember currentMember = currentMemberProvider.currentMember();
        Wiki wiki = findWiki(wikiId);
        requireManageable(currentMember, wiki);
        Page<WikiChatMessage> found = wikiChatMessageRepository.findConversation(
                wiki.scopeKey(), chatPage(page, size));
        List<WikiChatMessageResponse> items = found.getContent().reversed().stream()
                .map(WikiChatMessageResponse::from)
                .toList();
        return new WikiChatMessageListResponse(
                items, found.getNumber() + 1, found.getSize(), found.getTotalElements(), found.getTotalPages());
    }

    private static Pageable chatPage(Integer page, Integer size) {
        int safePage = page == null ? 1 : page;
        int safeSize = size == null ? DEFAULT_CHAT_PAGE_SIZE : size;
        if (safePage < 1) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "page는 1 이상이어야 합니다.");
        }
        if (safeSize < 1 || safeSize > MAX_CHAT_PAGE_SIZE) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "size는 1 이상 100 이하여야 합니다.");
        }
        return PageRequest.of(safePage - 1, safeSize, NEWEST_FIRST);
    }

    /**
     * 지시를 AI 에 보내고 결과를 반영합니다.
     *
     * <p>AI 응답은 몇 분씩 걸린다. 그동안 트랜잭션을 열어 두면 DB 연결을 하나씩 붙잡아, 기다리는
     * 사람이 연결 수만큼만 있어도 서비스 전체가 멈춘다. 그래서 준비와 반영만 짧은 트랜잭션으로 하고,
     * 그 사이에 위키가 바뀌지 않았는지는 공간 버전으로 확인한다.
     *
     * <p>지시 자료는 AI 가 근거로 달아야 해서 부르기 전에 커밋한다. 반영하지 못하고 끝나면 지운다.
     */
    public WikiChatReplyResponse sendChatMessage(long wikiId, String content) {
        CurrentMember currentMember = currentMemberProvider.currentMember();
        EditDraft draft = transaction.execute(status -> prepareEdit(currentMember, wikiId, content));
        // 자기 트랜잭션을 따로 여는 작업이라 준비 트랜잭션 안에서 부르면 연결을 두 개 쓴다.
        long adminInstructionDocumentId = adminInstructionDocumentService.create(
                wikiId, currentMember.memberId(), draft.instruction());
        try {
            WikiEditResponse response = requestEdit(draft, adminInstructionDocumentId);
            return transaction.execute(status ->
                    publishEdit(currentMember, draft, adminInstructionDocumentId, response));
        } catch (RuntimeException failure) {
            discardInstruction(adminInstructionDocumentId, failure);
            throw failure;
        }
    }

    /** 지우지 못해도 사용자에게는 원래 실패를 알린다. 남은 자료는 관리자가 자료 목록에서 지울 수 있다. */
    private void discardInstruction(long documentId, RuntimeException failure) {
        try {
            adminInstructionDocumentService.discard(documentId);
        } catch (RuntimeException cleanupFailure) {
            failure.addSuppressed(cleanupFailure);
            log.warn("반영하지 못한 관리자 지시 자료를 지우지 못했습니다: documentId={}", documentId, cleanupFailure);
        }
    }

    private EditDraft prepareEdit(CurrentMember currentMember, long wikiId, String content) {
        Wiki wiki = findWiki(wikiId);
        requireManageable(currentMember, wiki);
        String instruction = requireContent(content);
        requireNoUnfinishedJob(wiki.scopeKey());
        long scopeVersion = wikiScopeRepository.findById(wiki.scopeKey())
                .orElseThrow(() -> new BusinessException(ErrorCode.WIKI_NOT_FOUND))
                .scopeVersion();
        return new EditDraft(wiki.id(), wiki.scopeKey(), wiki.wikiPath(), scopeVersion, instruction,
                recentChatHistory(wiki));
    }

    private WikiChatReplyResponse publishEdit(
            CurrentMember currentMember,
            EditDraft draft,
            long adminInstructionDocumentId,
            WikiEditResponse response
    ) {
        // 지시 자료를 공간보다 먼저 잠근다. 공간 삭제와 같은 순서(문서 → 카테고리 → 공간)다. 아무것도 고치지 않으면
        // 아래에서 이 자료의 연결을 거두는데, 공간을 먼저 잠그면 그 자료를 잠근 채 공간을 기다리는 삭제와 서로 멈춘다.
        documentRepository.findByIdForUpdate(adminInstructionDocumentId);
        Wiki wiki = lockUnchangedWiki(draft);
        // AI 가 답하는 몇 분 사이에 공간 관리자에서 빠졌을 수 있다.
        requireManageable(currentMember, wiki);
        requireAdminInstructionEvidence(response, adminInstructionDocumentId);
        // 지시 원본은 이미 별도 트랜잭션에서 연결됐다. 현재 연결을 유지하며 반영한다.
        wiki.addDocumentRefs(List.of(adminInstructionDocumentId));
        // 지시가 아무 변경으로도 이어지지 않으면(거부·무변경) 하이드레이션용으로 선제 연결한
        // 지시 문서를 근거에서 회수한다. 본문 변경은 requireAdminInstructionEvidence 가 인용을
        // 보장하고, 관계·카테고리 변경은 지시가 이행된 것이라 변경 이력으로서 연결을 남긴다.
        // (S15P11B106-303)
        if (repliedWithoutAnyChange(response)) {
            wiki.removeDocumentRef(adminInstructionDocumentId);
            documentRepository.findById(adminInstructionDocumentId).ifPresent(Document::clearWikiRefs);
        }

        WikiChatMessage adminMessage = wikiChatMessageRepository.save(
                WikiChatMessage.fromAdmin(wiki, currentMember.memberId(), draft.instruction())
        );
        // 수정 반영으로 제목이 바뀔 수 있으므로 에이전트 메시지는 반영 뒤에 만든다.
        List<Long> affectedWikiIds = applier.apply(wiki.scopeKey(), response);
        WikiChatMessage agentMessage = wikiChatMessageRepository.save(
                WikiChatMessage.fromAgent(resolveAgentSubjectWiki(wiki, affectedWikiIds), response.agentMessage())
        );

        return new WikiChatReplyResponse(
                WikiChatMessageResponse.from(adminMessage),
                WikiChatMessageResponse.from(agentMessage),
                toDetail(wiki)
        );
    }

    /**
     * 에이전트 메시지를 어느 위키에 연결할지 정한다(S15P11B106-243).
     *
     * <p>{@code applier.apply(...)}가 돌려주는 목록은 이번 지시로 실제 생성·수정된(임시 ID 치환이
     * 끝난) 위키 ID다 — 관리자가 보던 위키가 아니라 **에이전트가 실제로 고친 위키**를 메시지의
     * {@code wiki_id}·{@code wiki_title_snapshot}으로 남겨야, 화면에서 그 메시지를 보고 어느
     * 위키가 바뀌었는지 바로 링크를 따라갈 수 있다.
     *
     * <p>{@code wiki_chat_message.wiki_id}는 위키 하나만 가리키는 단일 FK라 여러 위키가 한 번에
     * 바뀌어도 첫 번째만 연결 대상으로 삼는다 — 나머지는 에이전트의 텍스트 응답 자체에 이미
     * 나열돼 있어 완전히 못 찾는 것은 아니다. 변경이 하나도 없었으면(예: 이미 반영된 상태) 관리자가
     * 보던 위키로 되돌아간다.
     */
    private Wiki resolveAgentSubjectWiki(Wiki fallback, List<Long> affectedWikiIds) {
        if (affectedWikiIds.isEmpty()) {
            return fallback;
        }
        return wikiRepository.findById(affectedWikiIds.get(0)).orElse(fallback);
    }

    /**
     * AI 에 보낼 대화 이력입니다. 공간의 대화 가운데 최근 {@value #AI_CHAT_HISTORY_SIZE}개만 시간순으로 보낸다 —
     * 통째로 보내면 오래 쓴 공간은 고칠 때마다 요청이 커지기만 한다.
     *
     * <p>관리자가 보는 대화는 같은 공간의 위키를 넘나든다(S15P11B106-220). 「아까처럼」 같은 말이 통하도록 공간의
     * 최근 대화를 보내되, 다른 위키에서 나눈 말에는 그 위키 제목을 붙여 지금 고칠 위키와 헷갈리지 않게 한다.
     * 계약(채팅 이력은 {@code senderType}·{@code content} 목록)은 그대로다.
     */
    private List<WikiEditRequest.ChatMessage> recentChatHistory(Wiki target) {
        List<WikiChatMessage> recent = wikiChatMessageRepository.findRecentConversation(
                target.scopeKey(), PageRequest.of(0, AI_CHAT_HISTORY_SIZE, NEWEST_FIRST));
        return recent.reversed().stream()
                .map(message -> new WikiEditRequest.ChatMessage(
                        message.senderType().apiValue(),
                        Objects.equals(message.wikiId(), target.id())
                                ? message.content()
                                : "(「%s」 위키에서) %s".formatted(message.wikiTitleSnapshot(), message.content())
                ))
                .toList();
    }

    /** 공간 관리자만 위키를 고칩니다. 볼 수도 없는 위키는 있는지조차 알리지 않습니다. */
    private void requireManageable(CurrentMember currentMember, Wiki wiki) {
        SpaceAccess access = spaceAccessPolicy.resolve(currentMember.memberId());
        if (!access.canManage(wiki.scopeKey())) {
            throw new BusinessException(
                    access.canRead(wiki.scopeKey()) ? ErrorCode.FORBIDDEN : ErrorCode.WIKI_NOT_FOUND);
        }
    }

    /** AI 를 부르기 전에 읽어 둔 값입니다. 트랜잭션 밖에서 쓰므로 엔티티를 담지 않는다. */
    private record EditDraft(
            long wikiId,
            String scopeKey,
            String wikiPath,
            long scopeVersion,
            String instruction,
            List<WikiEditRequest.ChatMessage> history
    ) {
    }

    private WikiEditResponse requestEdit(EditDraft draft, long adminInstructionDocumentId) {
        String capability = wikiCapabilityService.issue(
                draft.scopeKey(), draft.scopeVersion(), Duration.ofMinutes(30));
        try {
            return aiClient.editWiki(new WikiEditRequest(
                    String.valueOf(draft.wikiId()),
                    draft.scopeKey(),
                    draft.instruction(),
                    draft.history(),
                    capability,
                    draft.scopeVersion(),
                    String.valueOf(adminInstructionDocumentId)
            ));
        } catch (AiClientException exception) {
            // AI 서버 미가동/연결 실패·타임아웃은 일시적 이용 불가 → 503. AI가 응답한 처리 실패는 기존 500 유지.
            if (exception.failureType().isServerUnavailable()) {
                throw new BusinessException(ErrorCode.AI_SERVER_UNAVAILABLE);
            }
            throw new BusinessException(ErrorCode.WIKI_EDIT_FAILED);
        } finally {
            wikiCapabilityService.revoke(capability);
        }
    }

    /** 공간 행을 잠그고, AI 가 읽은 뒤로 위키가 그대로인지 확인한 다음 최신 위키를 돌려줍니다. */
    private Wiki lockUnchangedWiki(EditDraft draft) {
        long version = wikiScopeRepository.findCurrentVersionForUpdate(draft.scopeKey()).orElse(-1L);
        Wiki wiki = wikiRepository.findById(draft.wikiId()).orElse(null);
        if (version != draft.scopeVersion() || wiki == null || !Objects.equals(draft.wikiPath(), wiki.wikiPath())) {
            throw new BusinessException(ErrorCode.RESOURCE_CONFLICT,
                    "고치는 사이에 이 공간의 위키가 바뀌었습니다. 바뀐 내용을 보고 다시 보내 주세요.");
        }
        return wiki;
    }

    private static boolean repliedWithoutAnyChange(WikiEditResponse response) {
        return response.wikiChanges().isEmpty()
                && response.categoryChanges().isEmpty()
                && response.relationChanges().isEmpty();
    }

    private void requireAdminInstructionEvidence(WikiEditResponse response, long documentId) {
        String requiredId = String.valueOf(documentId);
        boolean missing = response.wikiChanges().stream().anyMatch(change ->
                change.evidence().stream().noneMatch(evidence -> requiredId.equals(evidence.documentId())));
        if (missing) {
            throw new BusinessException(ErrorCode.WIKI_EDIT_FAILED);
        }
    }

    // TODO(팀 협업): 아래 Wiki 상세 조립 로직은 WikiQueryService.toDetail과 사실상 동일하다
    //  (공용 컴포넌트 추출 여부는 WikiQueryService 쪽 TODO 를 따른다).
    //  무방향 판정이 두 곳에 있다 — 위 TODO 의 추출 대상.
    private WikiDetailResponse toDetail(Wiki wiki) {
        return new WikiDetailResponse(
                String.valueOf(wiki.id()),
                wiki.title(),
                readWikiContent(wiki),
                category(wiki.wikiCategoryId()),
                wiki.scopeKey(),
                evidenceDocumentSummaries(wiki.scopeKey(), wiki.documentRefs()),
                relatedWikis(wiki.scopeKey(), wiki.id(), wiki.wikiRefs()),
                wiki.updatedAt()
        );
    }

    private WikiDetailResponse.Category category(long wikiCategoryId) {
        return wikiCategoryRepository.findById(wikiCategoryId)
                .map(category -> new WikiDetailResponse.Category(
                        String.valueOf(category.id()),
                        category.name()
                ))
                .orElse(null);
    }

    /**
     * 위키의 근거 자료입니다. 그 위키의 공간에 있는 자료만 보인다 — 다른 공간으로 옮긴 자료는 옛 공간에서 빼는 일이
     * 끝나기 전에도 근거로 보이면 안 된다. 옮긴 공간을 볼 수 없는 사람에게 파일을 열어 주게 된다. 지운 자료도 빼고 본다.
     */
    private List<WikiDetailResponse.EvidenceDocument> evidenceDocumentSummaries(
            String scopeKey, List<Long> documentRefs) {
        if (documentRefs.isEmpty()) {
            return List.of();
        }
        Map<Long, Document> documentsById = new LinkedHashMap<>();
        documentRepository.findAllById(documentRefs).stream()
                .filter(document -> scopeKey.equals(document.scopeKey()) && !document.isDeleted())
                .forEach(document -> documentsById.put(document.id(), document));
        return documentRefs.stream()
                .map(documentsById::get)
                .filter(document -> document != null)
                .map(document -> WikiDetailResponse.EvidenceDocument.of(
                        document.id(),
                        document.originalFileName()
                ))
                .toList();
    }

    /**
     * 관련 Wiki 는 무방향입니다 (FR-WIKI-010). 내 목록에 있는 것과 <b>나를 가리키는 것</b>을
     * 합쳐 돌려줍니다.
     *
     * <p>저장이 양쪽 JSON 을 함께 바꾸므로(DR-003) 원칙적으로는 내 목록만 읽어도 충분합니다.
     * 역방향까지 읽는 이유는 두 가지입니다 — 반영 경로가 source 에만 쓰던 기간에 쌓인 반쪽
     * 관계가 보정 전에도 화면에 맞게 보여야 하고, 이후 어떤 경로로 반쪽이 생겨도 화면은
     * 옳아야 합니다. {@code InternalWikiQueryService#relations} 가 이미 같은 방식입니다.
     *
     * <p>순서는 내 목록의 저장 순서 → 나를 가리키는 쪽 id 순이며, 요청마다 달라지면 안 됩니다.
     */
    private List<WikiDetailResponse.RelatedWiki> relatedWikis(
            String scopeKey, long wikiId, List<Long> wikiRefs) {
        List<Wiki> inScope = wikiRepository.findAllByScopeKey(scopeKey);
        Map<Long, Wiki> inScopeById = new LinkedHashMap<>();
        inScope.forEach(candidate -> inScopeById.put(candidate.id(), candidate));

        // 내 목록은 저장된 순서를 지킨다. 화면 순서가 요청마다 흔들리지 않아야 한다.
        Map<Long, Wiki> relatedById = new LinkedHashMap<>();
        for (Long refId : wikiRefs) {
            Wiki related = inScopeById.get(refId);
            if (related != null) {
                relatedById.put(refId, related);
            }
        }
        // 나를 가리키는 쪽은 저장된 순서가 없으므로 id 순으로 고정한다.
        inScope.stream()
                .filter(candidate -> candidate.id() != wikiId)
                .filter(candidate -> candidate.wikiRefs().contains(wikiId))
                .sorted(Comparator.comparing(Wiki::id))
                .forEach(candidate -> relatedById.putIfAbsent(candidate.id(), candidate));

        return relatedById.values().stream()
                .map(related -> new WikiDetailResponse.RelatedWiki(
                        String.valueOf(related.id()),
                        related.pageKey(),
                        related.title()
                ))
                .toList();
    }

    private Wiki findWiki(long wikiId) {
        return wikiRepository.findById(wikiId)
                .orElseThrow(() -> new BusinessException(ErrorCode.WIKI_NOT_FOUND));
    }

    private void requireNoUnfinishedJob(String scopeKey) {
        if (aiJobRepository.existsByScopeKeyAndStatusIn(scopeKey, UNFINISHED_JOB_STATUSES)) {
            throw new BusinessException(ErrorCode.WIKI_EDIT_IN_PROGRESS);
        }
    }

    private static String requireContent(String content) {
        if (content == null || content.isBlank()) {
            throw new BusinessException(ErrorCode.EMPTY_CHAT_CONTENT);
        }
        return content.trim();
    }

    private String readWikiContent(Wiki wiki) {
        if (wiki.wikiPath() == null || wiki.wikiPath().isBlank()) {
            return "";
        }
        try {
            return wikiFileStorage.readWikiMarkdown(wiki.wikiPath());
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
