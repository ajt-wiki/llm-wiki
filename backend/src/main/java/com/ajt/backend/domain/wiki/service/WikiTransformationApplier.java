package com.ajt.backend.domain.wiki.service;

import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.wiki.model.Wiki;
import com.ajt.backend.domain.wiki.model.WikiCategory;
import com.ajt.backend.domain.wiki.repository.WikiCategoryRepository;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import com.ajt.backend.domain.wiki.storage.RetiredWikiFiles;
import com.ajt.backend.domain.wiki.storage.WikiFileMutation;
import com.ajt.backend.domain.wiki.storage.WikiFileStorage;
import com.ajt.backend.global.ai.client.WikiEditResponse;
import com.ajt.backend.global.ai.client.WikiTransformationResponse.CategoryChange;
import com.ajt.backend.global.ai.client.WikiTransformationResponse.Evidence;
import com.ajt.backend.global.ai.client.WikiTransformationResponse.IndexEntry;
import com.ajt.backend.global.ai.client.WikiTransformationResponse.RelationChange;
import com.ajt.backend.global.ai.client.WikiTransformationResponse.WikiChange;
import com.ajt.backend.global.ai.client.WikiTransformationResponse;
import com.ajt.backend.global.text.TextLimit;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * FastAPI Wiki 변환·수정 결과를 Spring Boot가 검증해 DB와 Wiki 파일에 반영합니다.
 *
 * <p>계약상 FastAPI는 구조화된 변경 결과만 돌려주고 실제 ID 발급과 링크·관계 검증은 Spring Boot가 합니다.
 * 새로 만들 Wiki·카테고리는 {@code tempWikiId}, {@code tempCategoryId}로 오고 이 클래스가 실제 ID로 바꿉니다.
 *
 * <p>반영 순서는 카테고리 → Wiki → 관계 → 목차입니다. 뒤 단계가 앞 단계에서 발급된 ID를 참조하기 때문입니다.
 *
 * <p>트랜잭션 안에서는 DB 가 지금 가리키는 파일을 덮어쓰거나 지우지 않습니다. 바뀐 본문과 목차는 새 경로에
 * 만들고 DB 가 그 경로를 가리키게 바꿉니다({@link WikiFileChanges}).
 */
@Component
public class WikiTransformationApplier {

    /** {@code wiki.title}·{@code wiki.summary} 칸의 길이입니다. */
    private static final int TITLE_MAX_LENGTH = 200;
    private static final int SUMMARY_MAX_LENGTH = 500;
    private static final int CATEGORY_NAME_MAX_LENGTH = 50;
    private static final String UNCATEGORIZED_NAME = "분류 없음";
    private static final String UNTITLED_WIKI = "제목 없는 Wiki";

    private static final Logger log = LoggerFactory.getLogger(WikiTransformationApplier.class);

    private static final String ACTION_CREATE = "create";
    private static final String ACTION_UPDATE = "update";
    private static final String ACTION_DELETE = "delete";
    private static final String ACTION_ADD = "add";
    private static final String ACTION_REMOVE = "remove";

    private final WikiRepository wikiRepository;
    private final WikiCategoryRepository wikiCategoryRepository;
    private final WikiFileStorage wikiFileStorage;
    private final WikiSearchIndexer wikiSearchIndexer;
    private final WikiMarkdownLinkValidator wikiMarkdownLinkValidator;
    private final WikiScopeRepository wikiScopeRepository;
    private final RetiredWikiFiles retiredWikiFiles;

    public WikiTransformationApplier(
            WikiRepository wikiRepository,
            WikiCategoryRepository wikiCategoryRepository,
            WikiFileStorage wikiFileStorage,
            WikiSearchIndexer wikiSearchIndexer,
            WikiMarkdownLinkValidator wikiMarkdownLinkValidator,
            WikiScopeRepository wikiScopeRepository,
            RetiredWikiFiles retiredWikiFiles
    ) {
        this.wikiRepository = wikiRepository;
        this.wikiCategoryRepository = wikiCategoryRepository;
        this.wikiFileStorage = wikiFileStorage;
        this.wikiSearchIndexer = wikiSearchIndexer;
        this.wikiMarkdownLinkValidator = wikiMarkdownLinkValidator;
        this.wikiScopeRepository = wikiScopeRepository;
        this.retiredWikiFiles = retiredWikiFiles;
    }

    /**
     * 변환 결과를 반영하고 생성·수정된 Wiki ID를 반환합니다. 반환값은 문서의 document_wiki_refs가 됩니다.
     */
    public List<Long> apply(String scopeKey, long documentId, WikiTransformationResponse response) {
        return applyResponse(scopeKey, documentId, null, response);
    }

    /**
     * AI 가 읽은 시점의 공간 버전과 같을 때만 반영합니다.
     *
     * @throws WikiScopeChangedException 그 사이 같은 공간의 위키가 바뀐 경우. 아무것도 반영하지 않는다
     */
    public List<Long> apply(
            String scopeKey, long documentId, long expectedScopeVersion, WikiTransformationResponse response
    ) {
        return applyResponse(scopeKey, documentId, expectedScopeVersion, response);
    }

    private List<Long> applyResponse(
            String scopeKey, Long documentId, Long expectedScopeVersion, WikiTransformationResponse response
    ) {
        return apply(
                scopeKey,
                documentId,
                expectedScopeVersion,
                response.categoryChanges(),
                response.wikiChanges(),
                response.relationChanges(),
                response.indexEntries(), null, null
        );
    }

    public PreparedPublication prepareReplacement(String scopeKey, long scopeVersion, WikiTransformationResponse response) {
        String version = UUID.randomUUID().toString();
        String prefix = "wiki/" + scopeKey + "/pages/.versions/" + version + "/";
        Map<WikiChange, String> paths = new LinkedHashMap<>();
        try {
            for (WikiChange change : nullSafe(response.wikiChanges())) {
                String action = action(change.action());
                String logicalPath;
                if (ACTION_CREATE.equals(action)) {
                    logicalPath = requireCreateWikiPath(change);
                    newPageAddress(scopeKey, logicalPath);
                } else if (ACTION_UPDATE.equals(action) && isPresent(change.contentMarkdown())) {
                    logicalPath = findWiki(scopeKey, change.wikiId()).logicalPath();
                } else {
                    continue;
                }
                String path = prefix + logicalPath.substring(logicalPath.lastIndexOf('/') + 1);
                paths.put(change, path);
                // 쓰기 전에 정리 대기열에 적는다. 쓴 뒤 적기 전에 서버가 꺼져도 남지 않고, 대기열은 DB 가 가리키는 동안 지우지 않는다.
                retiredWikiFiles.retire(List.of(path));
                wikiFileStorage.storeWikiMarkdown(path, requireContent(change));
            }
            return new PreparedPublication(scopeVersion, version, Map.copyOf(paths));
        } catch (IOException exception) {
            discardPreparedPaths(paths.values());
            throw new UncheckedIOException(exception);
        } catch (RuntimeException exception) {
            discardPreparedPaths(paths.values());
            throw exception;
        }
    }

    public void discardPreparedReplacement(PreparedPublication publication) {
        discardPreparedPaths(publication.paths().values());
    }

    private void discardPreparedPaths(Iterable<String> paths) {
        for (String path : paths) {
            try {
                wikiFileStorage.deleteWikiMarkdown(path);
            } catch (IOException exception) {
                log.warn("공개되지 않은 Wiki 파일을 정리하지 못했습니다: {}", path, exception);
            }
        }
    }

    public List<Long> applyPreparedReplacement(
            String scopeKey, long documentId, WikiTransformationResponse response,
            PreparedPublication publication, Set<String> retiredFiles
    ) {
        return apply(scopeKey, documentId, publication.scopeVersion(), response.categoryChanges(),
                response.wikiChanges(), response.relationChanges(), response.indexEntries(), publication, retiredFiles);
    }

    public record PreparedPublication(long scopeVersion, String version, Map<WikiChange, String> paths) {}

    /**
     * 원본문서가 이 범위에서 빠진 결과를 반영합니다. (FR-DOC-003 범위 변경·삭제)
     *
     * <p>문서 참조를 자동으로 더하지 않는다 — 빠지는 문서를 근거로 다시 적으면 안 되기 때문이다.
     * 반영이 끝난 뒤 이 범위에 남은 Wiki의 {@code documentRefs}에서 빠진 문서를 지운다. AI가
     * 응답의 근거 배열에 그 문서를 실어 보내도 이 단계에서 정리된다.
     *
     * <p>반영 <b>전에</b> 이 문서를 근거로 삼던 Wiki 수를 세어 함께 돌려준다(S15P11B106-225).
     * 호출자가 「걷어낼 것이 있었는데 AI가 아무것도 안 했다」를 판정하는 근거다. 반영 뒤에 세면
     * 참조가 이미 지워졌거나 Wiki 자체가 삭제돼 그 구분을 할 수 없다.
     */
    public RemovedDocumentResult applyRemovedDocument(
            String scopeKey,
            long documentId,
            WikiTransformationResponse response
    ) {
        return applyRemovedDocument(scopeKey, documentId, null, response);
    }

    /** AI 가 읽은 시점의 공간 버전과 같을 때만 걷어내기를 반영합니다. */
    public RemovedDocumentResult applyRemovedDocument(
            String scopeKey,
            long documentId,
            Long expectedScopeVersion,
            WikiTransformationResponse response
    ) {
        requireScopeVersion(lockScope(scopeKey), expectedScopeVersion);
        long referencingWikiCount = wikiRepository.findAllByScopeKey(scopeKey).stream()
                .filter(wiki -> wiki.documentRefs().contains(documentId))
                .count();
        if (referencingWikiCount > 0 && response.wikiChanges().isEmpty()) {
            // 본문에서 뺀 것이 없으니 근거 기록도 남긴다. 기록만 지우면 다시 시도할 때 「뺄 위키가 없다」가 되어,
            // 위키에 내용이 남은 채로 자료만 지워진다.
            return new RemovedDocumentResult(List.of(), (int) referencingWikiCount);
        }
        List<Long> affectedWikiIds = applyResponse(scopeKey, null, expectedScopeVersion, response);
        for (Wiki wiki : wikiRepository.findAllByScopeKey(scopeKey)) {
            if (wiki.documentRefs().contains(documentId)) {
                wiki.removeDocumentRef(documentId);
            }
        }
        return new RemovedDocumentResult(affectedWikiIds, (int) referencingWikiCount);
    }

    /**
     * 걷어내기 반영 결과입니다.
     *
     * @param affectedWikiIds      반영으로 바뀐 Wiki. 삭제된 Wiki는 여기 들어가지 않는다
     * @param referencingWikiCount 반영 <b>전에</b> 이 문서를 근거로 삼던 Wiki 수
     */
    public record RemovedDocumentResult(List<Long> affectedWikiIds, int referencingWikiCount) {

        public RemovedDocumentResult {
            affectedWikiIds = List.copyOf(affectedWikiIds);
        }
    }

    /**
     * 근거가 삭제 문서 하나뿐인 Wiki를 AI 호출 <b>전에</b> 결정적으로 삭제합니다.
     *
     * <p>"근거가 전부 사라진 페이지의 삭제"는 판단이 필요 없는 기계적 규칙인데 에이전트에게
     * 맡겨져 있었다. 지울 페이지를 다른 페이지가 링크하면 지시 규칙(목록 밖 수정 금지 vs
     * dangling-link 정리)이 충돌해, 에이전트가 같은 read 를 반복하다 호출 상한에서 죽었다
     * (2026-08-07 LangSmith 실측 — 같은 페이지 전문 read 53연속, 토큰 339만 소진).
     *
     * <p>삭제 절차는 {@code ACTION_DELETE} 반영과 같다(파일·검색 색인·행·관계 참조). 추가로
     * 남은 Wiki 본문에서 삭제된 페이지로 향하는 마크다운 링크를 <b>평문화</b>한다 — 링크
     * 표기만 걷어내고 텍스트는 남긴다. 그 문장의 사실은 다른 근거가 받치고 있고, 데드락의
     * 원인이던 dangling-link 를 여기서 원천 제거해야 남은 수술을 에이전트에게 맡길 수 있다.
     */
    public PruneResult pruneFullyDependentWikis(String scopeKey, long documentId, String originalFileName) {
        WikiScope scope = lockScope(scopeKey);
        List<Wiki> scopeWikis = wikiRepository.findAllByScopeKey(scopeKey);
        List<Wiki> fullyDependent = scopeWikis.stream()
                .filter(wiki -> !wiki.documentRefs().isEmpty())
                .filter(wiki -> wiki.documentRefs().stream().allMatch(ref -> ref == documentId))
                .toList();
        // 혼합 참조 생존자 중 본문에 인용이 없는 것 — refs 는 메타데이터라 본문과 어긋날 수
        // 있고(중복 업로드 오염 등), 어긋난 참조를 남기면 걷어내기 가드(S15P11B106-225)가
        // 「참조는 있는데 변경 0건」오탐을 낸다(2026-08-07 문서 44 실측). 전부의존 판정은
        // 건드리지 않는다 — 그쪽 의미(근거가 이 문서뿐이면 삭제)는 refs 가 정본이다.
        List<Wiki> staleRefWikis = scopeWikis.stream()
                .filter(wiki -> !fullyDependent.contains(wiki))
                .filter(wiki -> wiki.documentRefs().contains(documentId))
                .filter(wiki -> !bodyCitesDocument(wiki, originalFileName))
                .toList();
        int remainingReferencingWikis = (int) scopeWikis.stream()
                .filter(wiki -> wiki.documentRefs().contains(documentId))
                .count() - fullyDependent.size() - staleRefWikis.size();
        // 참조 정리는 DB 만 바꾼다 — 파일 변이 없이 먼저 처리한다. 근거 목록이 바뀌므로
        // 스냅샷 일관성(구판 DR-030)을 위해 버전은 올린다.
        for (Wiki wiki : staleRefWikis) {
            wiki.removeDocumentRef(documentId);
        }
        if (fullyDependent.isEmpty()) {
            if (!staleRefWikis.isEmpty()) {
                scope.incrementScopeVersion();
            }
            return new PruneResult(List.of(), 0, staleRefWikis.size(), remainingReferencingWikis);
        }

        WikiFileChanges files = beginFileChanges(null);
        try {
            Set<Long> deletedWikiIds = new LinkedHashSet<>();
            Set<String> deletedPageFiles = new LinkedHashSet<>();
            List<PrunedWiki> deletedWikis = new ArrayList<>();
            for (Wiki wiki : fullyDependent) {
                // delete() 후에는 행을 다시 조회할 수 없으니 이력에 필요한 ID·제목을 먼저 잡아 둔다.
                deletedWikis.add(new PrunedWiki(wiki.id(), wiki.title()));
                files.supersede(wiki.wikiPath());
                wikiSearchIndexer.deleteByWikiId(wiki.id());
                wikiRepository.delete(wiki);
                deletedWikiIds.add(wiki.id());
                deletedPageFiles.add(wiki.pageKey() + ".md");
            }
            removeDanglingWikiRefs(scopeKey, deletedWikiIds);
            int flattenedLinkPages = flattenLinksToDeletedPages(scopeKey, deletedPageFiles, files);
            storeIndex(files, scope, WikiIndex.render(liveEntries(scopeKey)));
            scope.incrementScopeVersion();
            files.finish();
            return new PruneResult(deletedWikis, flattenedLinkPages,
                    staleRefWikis.size(), remainingReferencingWikis);
        } catch (RuntimeException exception) {
            files.abort(exception);
            throw exception;
        }
    }

    /**
     * 본문이 이 문서를 각주로 인용하는지 봅니다. 각주는 원본 파일명으로 문서를 가리키므로
     * 파일명 포함 여부가 판정이다. NFC 로 정규화한다 — macOS 업로드 파일명은 NFD 로 와서
     * 정규화 없이는 같은 이름을 다른 글자로 본다(S15P11B106-278 과 같은 함정).
     * 파일명을 모르면(문서 행 소실) 보수적으로 인용 있음으로 취급한다.
     */
    private boolean bodyCitesDocument(Wiki wiki, String originalFileName) {
        if (originalFileName == null || originalFileName.isBlank()) {
            return true;
        }
        String fileName = Normalizer.normalize(originalFileName, Normalizer.Form.NFC);
        String markdown = Normalizer.normalize(readWikiMarkdown(wiki), Normalizer.Form.NFC);
        return markdown.contains(fileName);
    }

    private static void requireScopeVersion(WikiScope scope, Long expectedScopeVersion) {
        if (expectedScopeVersion != null && scope.scopeVersion() != expectedScopeVersion) {
            throw new WikiScopeChangedException();
        }
    }

    private WikiScope lockScope(String scopeKey) {
        return wikiScopeRepository.findByIdForUpdate(scopeKey)
                .orElseThrow(() -> new IllegalStateException("Wiki 공간을 찾을 수 없습니다: " + scopeKey));
    }

    /**
     * 남은 Wiki 본문에서 삭제된 페이지로 향하는 링크를 평문화합니다: {@code [텍스트](pages/키.md)} → 텍스트.
     */
    private int flattenLinksToDeletedPages(
            String scopeKey,
            Set<String> deletedPageFiles,
            WikiFileChanges files
    ) {
        Pattern deletedPageLink = deletedPageLinkPattern(deletedPageFiles);
        int flattenedLinkPages = 0;
        for (Wiki wiki : wikiRepository.findAllByScopeKey(scopeKey)) {
            String markdown = readWikiMarkdown(wiki);
            String flattened = deletedPageLink.matcher(markdown).replaceAll("$1");
            if (!flattened.equals(markdown)) {
                files.supersede(wiki.wikiPath());
                wiki.assignStoragePath(files.createPage(scopeKey, wiki.logicalPath(), flattened));
                wikiSearchIndexer.replace(wiki, flattened);
                flattenedLinkPages++;
            }
        }
        return flattenedLinkPages;
    }

    private static Pattern deletedPageLinkPattern(Set<String> deletedPageFiles) {
        String fileNames = deletedPageFiles.stream()
                .map(Pattern::quote)
                .collect(Collectors.joining("|"));
        // 상대 경로 접두(../, wiki/ALL/ 등)를 허용한다 — 화면·에이전트 양쪽 링크 표기와 같은 규칙.
        return Pattern.compile("\\[([^\\]]*)\\]\\((?:[^()\\s]*?/)?pages/(?:" + fileNames + ")\\)");
    }

    private String readWikiMarkdown(Wiki wiki) {
        try {
            return wikiFileStorage.readWikiMarkdown(wiki.wikiPath());
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /**
     * 결정적 프리패스 결과입니다.
     *
     * @param deletedWikis              지운 Wiki ID·제목 스냅샷 — 삭제 이력과 관리자 요약에 싣는다
     * @param flattenedLinkPages        삭제된 페이지로 향하는 링크를 평문화한 Wiki 수
     * @param detachedStaleRefWikis     본문 인용이 없어 참조만 정리한 Wiki 수(S15P11B106-312)
     * @param remainingReferencingWikis 프리패스 뒤에도 본문으로 이 문서를 인용하는 Wiki 수.
     *                                  0이면 걷어낼 것이 없으므로 AI 를 부를 필요가 없다
     */
    public record PruneResult(
            List<PrunedWiki> deletedWikis,
            int flattenedLinkPages,
            int detachedStaleRefWikis,
            int remainingReferencingWikis
    ) {

        public PruneResult {
            deletedWikis = List.copyOf(deletedWikis);
        }

        /** 기존 관리자 요약 문구가 제목만 필요로 할 때 쓰는 파생값입니다. */
        public List<String> deletedWikiTitles() {
            return deletedWikis.stream().map(PrunedWiki::title).toList();
        }
    }

    /** Wiki 행이 사라지기 전에 잡아 두는 삭제 이력 스냅샷입니다. */
    public record PrunedWiki(long wikiId, String title) {
    }

    /**
     * 관리자 대화로 지시한 Wiki 수정 결과를 반영합니다.
     *
     * <p>변경 목록 구조는 변환 응답과 같아 같은 반영 로직을 씁니다.
     * 다만 새 원본문서가 없으므로 문서 참조를 자동으로 더하지 않고, AI가 준 근거 문서만 반영합니다.
     */
    public List<Long> apply(String scopeKey, WikiEditResponse response) {
        return apply(
                scopeKey,
                null,
                null,
                response.categoryChanges(),
                response.wikiChanges(),
                response.relationChanges(),
                response.indexEntries(), null, null
        );
    }

    private List<Long> apply(
            String scopeKey,
            Long originDocumentId,
            Long expectedScopeVersion,
            List<CategoryChange> categoryChanges,
            List<WikiChange> wikiChanges,
            List<RelationChange> relationChanges,
            List<IndexEntry> indexEntries,
            PreparedPublication publication,
            Set<String> retiredFiles
    ) {
        WikiScope scope = lockScope(scopeKey);
        requireScopeVersion(scope, expectedScopeVersion);
        // 원본 교체는 옛 파일을 호출자가 커밋 뒤에 맡기므로 그 목록에 더한다.
        WikiFileChanges files = beginFileChanges(publication == null ? null : retiredFiles);
        try {
            Map<String, Long> categoryIdsByRef = applyCategoryChanges(scopeKey, categoryChanges);
            Set<String> allowedWikiAddresses = allowedWikiAddresses(scopeKey, nullSafe(wikiChanges));
            WikiChangeResult wikiResult = applyWikiChanges(
                    scopeKey,
                    originDocumentId,
                    nullSafe(wikiChanges),
                    categoryIdsByRef,
                    allowedWikiAddresses,
                    files, publication
            );
            applyRelationChanges(
                    scopeKey,
                    nullSafe(relationChanges),
                    wikiResult.wikiIdsByRef(),
                    wikiResult.deletedWikiIds()
            );
            applySummaries(scopeKey, nullSafe(indexEntries), wikiResult.wikiIdsByRef());
            storeIndex(files, scope, WikiIndex.render(liveEntries(scopeKey)));
            if (publication != null || !nullSafe(categoryChanges).isEmpty() || !nullSafe(wikiChanges).isEmpty()
                    || !nullSafe(relationChanges).isEmpty() || !nullSafe(indexEntries).isEmpty()) {
                scope.incrementScopeVersion();
            }
            files.finish();
            return List.copyOf(wikiResult.affectedWikiIds());
        } catch (RuntimeException exception) {
            files.abort(exception);
            throw exception;
        }
    }

    static boolean isDelete(WikiChange change) {
        return ACTION_DELETE.equals(action(change.action()));
    }

    private Map<String, Long> applyCategoryChanges(String scopeKey, List<CategoryChange> changes) {
        Map<String, Long> categoryIdsByRef = new LinkedHashMap<>();
        for (CategoryChange change : nullSafe(changes)) {
            switch (action(change.action())) {
                case ACTION_CREATE -> {
                    long createdId = createOrReuseCategory(scopeKey, change.name());
                    if (change.tempCategoryId() != null && !change.tempCategoryId().isBlank()) {
                        categoryIdsByRef.put(change.tempCategoryId(), createdId);
                    }
                }
                case ACTION_UPDATE -> {
                    // 이름이 비어 오면 지금 이름을 둔다. 길면 칸에 맞춘다 — 이름 하나로 공간 전체 반영이 깨지지 않게.
                    if (isPresent(change.name())) {
                        findCategory(scopeKey, change.categoryId()).changeName(categoryName(change.name()));
                    }
                }
                case ACTION_DELETE -> deleteCategory(scopeKey, change.categoryId());
                default -> throw new IllegalArgumentException(
                        "지원하지 않는 카테고리 변경 동작입니다: " + change.action()
                );
            }
        }
        return categoryIdsByRef;
    }

    /**
     * AI 가 만들자는 카테고리를 만든다. 이름이 비면 「분류 없음」, 길면 칸(50자)에 맞추고, 같은 이름이 이미 있으면
     * 새로 만들지 않고 그 카테고리를 쓴다 — 같은 공간에 같은 이름은 둘 수 없어 저장이 깨지기 때문이다.
     */
    private long createOrReuseCategory(String scopeKey, String aiName) {
        String name = isPresent(aiName) ? categoryName(aiName) : UNCATEGORIZED_NAME;
        Optional<WikiCategory> sameName = wikiCategoryRepository.findAllByScopeKeyOrderByNameAsc(scopeKey).stream()
                .filter(category -> category.name().equals(name))
                .findFirst();
        if (sameName.isPresent()) {
            return sameName.get().id();
        }
        return wikiCategoryRepository.saveAndFlush(WikiCategory.create(scopeKey, name, null)).id();
    }

    private static String categoryName(String aiName) {
        return aiText(aiName, CATEGORY_NAME_MAX_LENGTH);
    }

    private void deleteCategory(String scopeKey, String categoryId) {
        WikiCategory category = findCategory(scopeKey, categoryId);
        if (wikiRepository.existsByWikiCategoryId(category.id())) {
            throw new IllegalStateException("Wiki가 남아 있는 카테고리는 삭제할 수 없습니다: " + category.name());
        }
        wikiCategoryRepository.delete(category);
    }

    private WikiChangeResult applyWikiChanges(
            String scopeKey,
            Long originDocumentId,
            List<WikiChange> changes,
            Map<String, Long> categoryIdsByRef,
            Set<String> allowedWikiAddresses,
            WikiFileChanges files,
            PreparedPublication publication
    ) {
        Map<String, Long> wikiIdsByRef = new LinkedHashMap<>();
        Set<Long> affectedWikiIds = new LinkedHashSet<>();
        Set<Long> deletedWikiIds = new LinkedHashSet<>();

        for (WikiChange change : changes) {
            switch (action(change.action())) {
                case ACTION_CREATE -> {
                    long categoryId = resolveCategoryId(scopeKey, change.wikiCategoryRef(), categoryIdsByRef);
                    Wiki created = wikiRepository.saveAndFlush(Wiki.create(scopeKey, categoryId, createTitle(change)));
                    created.assignStoragePath(requireCreateWikiPath(change));
                    created.addDocumentRefs(evidenceDocumentIds(publication == null ? originDocumentId : null, change.evidence()));
                    String contentMarkdown = requireContent(change);
                    validateWikiLinks(contentMarkdown, allowedWikiAddresses);
                    applyContent(files, created, change, contentMarkdown, publication);
                    wikiSearchIndexer.replace(created, contentMarkdown);
                    wikiRepository.save(created);
                    if (change.tempWikiId() != null && !change.tempWikiId().isBlank()) {
                        wikiIdsByRef.put(change.tempWikiId(), created.id());
                    }
                    affectedWikiIds.add(created.id());
                }
                case ACTION_UPDATE -> {
                    Wiki wiki = findWiki(scopeKey, change.wikiId());
                    if (isPresent(change.title())) {
                        wiki.changeTitle(aiTitle(change.title()));
                    }
                    if (isPresent(change.wikiCategoryRef())) {
                        wiki.changeCategory(resolveCategoryId(scopeKey, change.wikiCategoryRef(), categoryIdsByRef));
                    }
                    if (isPresent(change.contentMarkdown())) {
                        validateWikiLinks(change.contentMarkdown(), allowedWikiAddresses);
                        files.supersede(wiki.wikiPath());
                        applyContent(files, wiki, change, change.contentMarkdown(), publication);
                        wikiSearchIndexer.replace(wiki, change.contentMarkdown());
                    }
                    if (publication == null) {
                        wiki.addDocumentRefs(evidenceDocumentIds(originDocumentId, change.evidence()));
                    } else if (isPresent(change.contentMarkdown())) {
                        wiki.removeDocumentRef(originDocumentId);
                        wiki.addDocumentRefs(evidenceDocumentIds(null, change.evidence()));
                    }
                    affectedWikiIds.add(wiki.id());
                }
                case ACTION_DELETE -> {
                    Wiki wiki = findWiki(scopeKey, change.wikiId());
                    files.supersede(wiki.wikiPath());
                    wikiSearchIndexer.deleteByWikiId(wiki.id());
                    wikiRepository.delete(wiki);
                    deletedWikiIds.add(wiki.id());
                    affectedWikiIds.remove(wiki.id());
                }
                default -> throw new IllegalArgumentException(
                        "지원하지 않는 Wiki 변경 동작입니다: " + change.action()
                );
            }
        }
        removeDanglingWikiRefs(scopeKey, deletedWikiIds);
        return new WikiChangeResult(wikiIdsByRef, affectedWikiIds, deletedWikiIds);
    }

    /** 새 본문 파일을 가리키게 합니다. 지금 가리키는 파일은 건드리지 않는다. */
    private void applyContent(
            WikiFileChanges files, Wiki wiki, WikiChange change, String markdown, PreparedPublication publication
    ) {
        if (publication == null) {
            wiki.assignStoragePath(files.createPage(wiki.scopeKey(), wiki.logicalPath(), markdown));
        } else {
            String path = java.util.Objects.requireNonNull(publication.paths().get(change));
            if (!wikiFileStorage.isReadable(path)) {
                throw new IllegalStateException("준비한 Wiki 파일을 읽을 수 없습니다.");
            }
            wiki.assignStoragePath(path);
        }
    }

    /**
     * 삭제된 Wiki를 가리키던 관계 참조를 남은 Wiki에서 지웁니다.
     * wiki_refs는 JSON 컬럼이라 FK가 없어 앱이 정리해야 합니다.
     */
    private void removeDanglingWikiRefs(String scopeKey, Set<Long> deletedWikiIds) {
        if (deletedWikiIds.isEmpty()) {
            return;
        }
        for (Wiki wiki : wikiRepository.findAllByScopeKey(scopeKey)) {
            deletedWikiIds.forEach(wiki::removeWikiRef);
        }
    }

    /**
     * Wiki 사이 관계 변경을 반영합니다.
     *
     * <p>같은 응답에서 삭제된 Wiki를 가리키는 관계는 건너뜁니다. AI는 지우는 페이지의 나가는 링크도
     * {@code remove} 관계로 함께 실어 보내는데, 그 시점에 원본 Wiki는 이미 사라져 찾을 수 없다.
     * 이것을 오류로 보면 문서 삭제 걷어내기가 통째로 실패해 문서를 영영 지울 수 없다
     * (「같은 Wiki 공간에서 찾을 수 없는 Wiki입니다」로 실패, S15P11B106-195 후속).
     * 삭제된 Wiki를 가리키던 참조는 {@link #removeDanglingWikiRefs}가 이미 정리했으므로 할 일도 없다.
     * 삭제되지 않은 Wiki를 가리키는 잘못된 참조는 여전히 오류로 남긴다 — 다른 공간 침범을 막는 검증이다.
     */
    private void applyRelationChanges(
            String scopeKey,
            List<RelationChange> changes,
            Map<String, Long> wikiIdsByRef,
            Set<Long> deletedWikiIds
    ) {
        for (RelationChange change : changes) {
            long sourceWikiId = resolveWikiRef(change.sourceWikiRef(), wikiIdsByRef);
            long targetWikiId = resolveWikiRef(change.targetWikiRef(), wikiIdsByRef);
            if (deletedWikiIds.contains(sourceWikiId) || deletedWikiIds.contains(targetWikiId)) {
                continue;
            }
            Wiki source = findWiki(scopeKey, sourceWikiId);
            Wiki target = findWiki(scopeKey, targetWikiId);
            switch (action(change.action())) {
                case ACTION_ADD -> linkWikis(source, target);
                case ACTION_REMOVE -> unlinkWikis(source, target);
                default -> throw new IllegalArgumentException(
                        "지원하지 않는 Wiki 관계 동작입니다: " + change.action()
                );
            }
        }
    }

    /**
     * Wiki-Wiki 관계는 무방향입니다 (구판 FR-WIKI-010). 양쪽 JSON 을 함께 바꿔야 하므로
     * (구판 DR-003) 호출자가 짝을 기억하지 않도록 여기서 묶습니다.
     *
     * <p>앞 판본은 {@code source.addWikiRef(target)} 만 불렀습니다. 한쪽만 저장되어
     * 반대쪽 상세 화면에서 관계가 보이지 않았고, 두 페이지가 서로 링크한 경우에만
     * 정상처럼 보여 간헐적 결함으로 나타났습니다.
     */
    private void linkWikis(Wiki source, Wiki target) {
        source.addWikiRef(target.id());
        target.addWikiRef(source.id());
    }

    private void unlinkWikis(Wiki source, Wiki target) {
        source.removeWikiRef(target.id());
        target.removeWikiRef(source.id());
    }

    /** AI 가 쓴 제목입니다. 칸보다 길다고 공간 전체 반영을 실패시키지 않고 앞부분만 남긴다. */
    private static String aiTitle(String title) {
        return aiText(title, TITLE_MAX_LENGTH);
    }

    /**
     * 새 Wiki 의 제목입니다. AI 가 제목을 비워 보내면 본문의 첫 제목(# …), 없으면 본문 첫 줄을 쓴다.
     * 제목 하나 때문에 문서 변환 전체를 버리지 않으려는 것이고, 사람은 Wiki 화면에서 제목을 고칠 수 있다.
     */
    private static String createTitle(WikiChange change) {
        if (isPresent(change.title())) {
            return aiTitle(change.title());
        }
        String content = change.contentMarkdown() == null ? "" : change.contentMarkdown();
        String firstLine = null;
        for (String line : content.split("\\R")) {
            String text = line.strip();
            if (text.isEmpty()) {
                continue;
            }
            String heading = text.replaceFirst("^#{1,6}\\s+", "");
            if (!heading.equals(text) && !heading.isBlank()) {
                return aiTitle(heading);
            }
            if (firstLine == null) {
                firstLine = text;
            }
        }
        return firstLine == null ? UNTITLED_WIKI : aiTitle(firstLine);
    }

    private static String aiText(String text, int maxLength) {
        return text == null ? null : TextLimit.cut(text.strip(), maxLength);
    }

    /**
     * AI 가 준 항목은 목차의 모양이 아니라 <b>요약의 제안</b>이다. 목차 파일 자체는
     * DB 로 그린다({@link #liveEntries}) — AI 가 언급하지 않은 Wiki 가 빠지거나, AI 가 항목을
     * 주지 않은 요청에서 옛 목차의 죽은 항목이 남는 것이 이 파일이 깨지는 두 경로였다.
     */
    private void applySummaries(
            String scopeKey, List<IndexEntry> indexEntries, Map<String, Long> wikiIdsByRef) {
        Map<Long, Wiki> wikisById = new LinkedHashMap<>();
        for (Wiki wiki : wikiRepository.findAllByScopeKey(scopeKey)) {
            wikisById.put(wiki.id(), wiki);
        }
        for (IndexEntry indexEntry : indexEntries) {
            long wikiId = resolveWikiRef(indexEntry.wikiRef(), wikiIdsByRef);
            Wiki wiki = wikisById.get(wikiId);
            // 같은 응답에서 삭제됐거나 다른 공간의 Wiki를 가리키는 항목은 무시한다.
            if (wiki == null) {
                continue;
            }
            // 요약이 비어 오면 지금 요약을 둔다. 지우라는 뜻이 아니라 AI 가 빠뜨린 것이다.
            if (isPresent(indexEntry.summary())) {
                wiki.changeSummary(aiText(indexEntry.summary(), SUMMARY_MAX_LENGTH));
            }
        }
    }

    /**
     * 목차는 그 공간의 <b>살아 있는 Wiki 전체</b>다. 정렬은 카테고리명 → 제목(사전순) —
     * 목차 파일은 사용자에게 보이지 않으므로 편집 의도를 담을 필요가 없고, 순서가 요청마다
     * 흔들리지 않는 것이 더 중요하다.
     */
    private List<WikiIndex.Entry> liveEntries(String scopeKey) {
        Map<Long, String> categoryNames = new LinkedHashMap<>();
        wikiCategoryRepository.findAllByScopeKeyOrderByNameAsc(scopeKey)
                .forEach(category -> categoryNames.put(category.id(), category.name()));
        return wikiRepository.findAllByScopeKey(scopeKey).stream()
                .sorted(Comparator
                        .comparing((Wiki wiki) ->
                                categoryNames.getOrDefault(wiki.wikiCategoryId(), ""))
                        .thenComparing(Wiki::title))
                .map(wiki -> new WikiIndex.Entry(
                        indexLinkTarget(scopeKey, wiki.logicalPath()), wiki.title(), wiki.summary()))
                .toList();
    }

    /**
     * 저장 경로에서 목차 링크 주소를 만든다: {@code wiki/{scopeKey}/pages/x.md} → {@code pages/x.md}.
     *
     * <p><b>{@code wikiId} 로 만들지 않는다.</b> AI 하이드레이션이 같은 {@code wiki_path} 로
     * 페이지 주소를 만들기 때문에(그쪽 {@code address_from_wiki_path}), 여기서 다른 출처를 쓰면
     * 두 이름이 갈린다. 갈린 이름을 메우는 변환이 실패한 항목은 {@code dangling-link} 로 그
     * 공간의 문서 처리를 영구히 막았다.
     */
    private static String indexLinkTarget(String scopeKey, String wikiPath) {
        String prefix = "wiki/" + scopeKey + "/";
        return wikiPath.startsWith(prefix) ? wikiPath.substring(prefix.length()) : wikiPath;
    }

    private long resolveCategoryId(String scopeKey, String categoryRef, Map<String, Long> categoryIdsByRef) {
        if (!isPresent(categoryRef)) {
            throw new IllegalArgumentException("wikiCategoryRef는 필수입니다.");
        }
        Long mapped = categoryIdsByRef.get(categoryRef);
        if (mapped != null) {
            return mapped;
        }
        return findCategory(scopeKey, categoryRef).id();
    }

    private long resolveWikiRef(String wikiRef, Map<String, Long> wikiIdsByRef) {
        if (!isPresent(wikiRef)) {
            throw new IllegalArgumentException("Wiki 참조값이 비어 있습니다.");
        }
        Long mapped = wikiIdsByRef.get(wikiRef);
        if (mapped != null) {
            return mapped;
        }
        return parseId(wikiRef, "Wiki 참조값");
    }

    private Wiki findWiki(String scopeKey, String wikiId) {
        return findWiki(scopeKey, parseId(wikiId, "wikiId"));
    }

    private Wiki findWiki(String scopeKey, long wikiId) {
        return wikiRepository.findById(wikiId)
                .filter(wiki -> wiki.belongsToScope(scopeKey))
                .orElseThrow(() -> new IllegalArgumentException(
                        "같은 Wiki 공간에서 찾을 수 없는 Wiki입니다: " + wikiId
                ));
    }

    private WikiCategory findCategory(String scopeKey, String categoryId) {
        long id = parseId(categoryId, "categoryId");
        return wikiCategoryRepository.findById(id)
                .filter(category -> category.belongsToScope(scopeKey))
                .orElseThrow(() -> new IllegalArgumentException(
                        "같은 Wiki 공간에서 찾을 수 없는 카테고리입니다: " + categoryId
                ));
    }

    /**
     * 변경에 딸린 근거 문서 ID입니다.
     * 문서 추가로 시작된 변환이면 그 문서를 항상 포함하고, 관리자 대화 수정이면 AI가 준 근거만 씁니다.
     */
    private List<Long> evidenceDocumentIds(Long originDocumentId, List<Evidence> evidence) {
        Set<Long> documentIds = new LinkedHashSet<>();
        if (originDocumentId != null) {
            documentIds.add(originDocumentId);
        }
        // 근거는 Wiki 에 덧붙는 참조다. 문서 번호를 읽을 수 없는 근거(파일 이름을 적었거나 비었음) 한 건은 빼고
        // 나머지와 Wiki 는 반영한다 — 그 한 건 때문에 문서 변환 전체를 버리지 않는다.
        for (Evidence item : nullSafe(evidence)) {
            if (item == null || !isPresent(item.documentId())) {
                continue;
            }
            try {
                documentIds.add(Long.parseLong(item.documentId().trim()));
            } catch (NumberFormatException unreadable) {
                log.warn("근거 문서 번호를 읽을 수 없어 뺍니다: {}", item.documentId());
            }
        }
        return List.copyOf(documentIds);
    }

    private String requireContent(WikiChange change) {
        if (!isPresent(change.contentMarkdown())) {
            throw new IllegalArgumentException("새로 만드는 Wiki의 본문이 비어 있습니다: " + change.title());
        }
        return change.contentMarkdown();
    }

    private String requireCreateWikiPath(WikiChange change) {
        if (!isPresent(change.wikiPath())) {
            throw new IllegalArgumentException("새로 만드는 Wiki의 wikiPath는 필수입니다: " + change.title());
        }
        return change.wikiPath();
    }

    private Set<String> allowedWikiAddresses(String scopeKey, List<WikiChange> changes) {
        Set<String> addresses = wikiRepository.findAllByScopeKey(scopeKey).stream()
                .map(Wiki::logicalPath)
                .map(path -> wikiAddress(scopeKey, path))
                .collect(Collectors.toCollection(LinkedHashSet::new));
        for (WikiChange change : changes) {
            if (!ACTION_CREATE.equals(action(change.action()))) {
                continue;
            }
            String address = newPageAddress(scopeKey, requireCreateWikiPath(change));
            if (!addresses.add(address)) {
                throw new IllegalArgumentException("같은 Wiki 공간에 이미 존재하는 wikiPath입니다: " + address);
            }
        }
        return addresses;
    }

    /**
     * 새 페이지 주소는 {@code pages/} 바로 아래 파일 하나여야 합니다. 본문 파일은 새 경로에 만들고 그 파일
     * 이름으로 주소를 되찾으므로({@link Wiki#logicalPath()}), 폴더가 끼면 주소가 바뀐다.
     */
    private String newPageAddress(String scopeKey, String wikiPath) {
        String address = wikiAddress(scopeKey, wikiPath);
        if (!address.matches("pages/[^/\\\\]+\\.md") || address.contains("..")) {
            throw new IllegalArgumentException("새 Wiki 페이지 주소가 유효하지 않습니다: " + address);
        }
        return address;
    }

    private String wikiAddress(String scopeKey, String wikiPath) {
        String prefix = "wiki/" + scopeKey + "/";
        if (!wikiPath.startsWith(prefix)) {
            throw new IllegalArgumentException("wikiPath는 해당 scope의 Wiki 경로여야 합니다: " + wikiPath);
        }
        return wikiPath.substring(prefix.length());
    }

    private void validateWikiLinks(String contentMarkdown, Set<String> allowedWikiAddresses) {
        wikiMarkdownLinkValidator.validate(contentMarkdown, allowedWikiAddresses);
    }

    /**
     * 목차는 DB 로 다시 그린다. 지금 목차와 같으면 새 파일을 만들지 않는다 — 바뀐 것이 없는 반영마다
     * 목차 파일이 하나씩 늘지 않게 한다.
     */
    private void storeIndex(WikiFileChanges files, WikiScope scope, String indexMarkdown) {
        if (indexMarkdown.equals(readIndex(scope))) {
            return;
        }
        files.supersede(scope.indexPath());
        scope.changeIndexPath(files.createIndex(scope.scopeKey(), indexMarkdown));
    }

    private String readIndex(WikiScope scope) {
        try {
            return scope.hasVersionedIndex()
                    ? wikiFileStorage.readWikiMarkdown(scope.indexPath())
                    : wikiFileStorage.readIndex(scope.scopeKey());
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /**
     * @param retiredByCaller 옛 파일을 호출자가 커밋 뒤에 직접 맡길 때 그 목록. {@code null} 이면 이 반영이 맡긴다
     */
    private WikiFileChanges beginFileChanges(Set<String> retiredByCaller) {
        try {
            return new WikiFileChanges(wikiFileStorage.beginMutation(), retiredByCaller);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    /**
     * 한 번의 반영이 쓰는 Wiki 파일입니다.
     *
     * <p>트랜잭션 안에서는 DB 가 지금 가리키는 파일을 덮어쓰거나 지우지 않는다. 바뀐 본문과 목차는 매번 새
     * 경로에 만들고 DB 가 그 경로를 가리키게 바꾼다. 커밋 전에는 누구나 옛 파일을 읽고, 서버가 언제 꺼져도
     * DB 와 DB 가 가리키는 파일이 서로 맞는다. 예전에는 같은 경로를 덮어쓰고 옛 본문을 메모리에만 두어,
     * 커밋 전에 꺼지면 파일만 새 내용이 되었고 커밋 전에도 다른 요청이 확정되지 않은 본문을 읽었다.
     *
     * <p>정리는 모두 정리 대기열({@link RetiredWikiFiles})에 맡긴다. 대기열은 지우기 전에 공간을 잠그고 DB 를
     * 다시 보므로, 커밋이 되든 안 되든 DB 가 가리키는 파일은 지우지 않는다. 그래서 새 파일은 만들기 전에,
     * 더는 가리키지 않게 될 옛 파일은 반영을 마친 커밋 전에 맡긴다. 어느 순간에 꺼져도 남는 파일이 없다.
     * 롤백되면 만든 파일은 기다리지 않고 바로 지운다.
     */
    private final class WikiFileChanges {

        private final WikiFileMutation mutation;
        private final Set<String> superseded;
        private final boolean retiredByCaller;

        private WikiFileChanges(WikiFileMutation mutation, Set<String> retiredByCaller) {
            this.mutation = mutation;
            this.retiredByCaller = retiredByCaller != null;
            this.superseded = retiredByCaller != null ? retiredByCaller : new LinkedHashSet<>();
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                // 파일을 만들기 전에 건다. 반영 중 예외를 누가 삼키고 커밋해도 DB 가 가리킨 새 파일은 남는다.
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        if (status == STATUS_ROLLED_BACK) {
                            rollbackQuietly();
                        }
                    }
                });
            }
        }

        /** 페이지 본문을 새 경로에 만들고 그 경로를 돌려줍니다. 파일 이름이 같아 페이지 주소는 그대로다. */
        String createPage(String scopeKey, String logicalPath, String markdown) {
            String fileName = logicalPath.substring(logicalPath.lastIndexOf('/') + 1);
            return create("wiki/" + scopeKey + "/pages/.versions/" + UUID.randomUUID() + "/" + fileName, markdown);
        }

        String createIndex(String scopeKey, String indexMarkdown) {
            return create("wiki/" + scopeKey + "/.versions/" + UUID.randomUUID() + "/index.md", indexMarkdown);
        }

        private String create(String path, String content) {
            retiredWikiFiles.retire(List.of(path));
            try {
                mutation.createWikiMarkdown(path, content);
            } catch (IOException exception) {
                throw new UncheckedIOException(exception);
            }
            return path;
        }

        /** 이 반영이 커밋되면 DB 가 더는 가리키지 않을 파일입니다. 지금 지우지 않는다 — 커밋 전에는 아직 누군가 읽는다. */
        void supersede(String path) {
            if (isPresent(path)) {
                superseded.add(path);
            }
        }

        /** 반영을 마쳤을 때 부릅니다. 원본 교체는 호출자가 커밋 뒤에 맡긴다. */
        void finish() {
            if (!retiredByCaller) {
                retiredWikiFiles.retire(superseded);
            }
        }

        /** 반영이 예외로 멈췄을 때 부릅니다. 트랜잭션 안이면 롤백이 확정된 뒤에 지운다. */
        void abort(RuntimeException exception) {
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                return;
            }
            try {
                mutation.rollback();
            } catch (IOException rollbackException) {
                exception.addSuppressed(rollbackException);
            }
        }

        private void rollbackQuietly() {
            try {
                mutation.rollback();
            } catch (IOException exception) {
                log.warn("롤백된 Wiki 반영이 만든 파일을 지우지 못했습니다. 정리 대기열이 다시 지운다", exception);
            }
        }
    }

    private static long parseId(String value, String fieldName) {
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException | NullPointerException exception) {
            throw new IllegalArgumentException(fieldName + " 값이 올바르지 않습니다: " + value);
        }
    }

    private static String action(String action) {
        if (action == null) {
            throw new IllegalArgumentException("변경 동작이 비어 있습니다.");
        }
        return action.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean isPresent(String value) {
        return value != null && !value.isBlank();
    }

    private static <T> List<T> nullSafe(List<T> values) {
        return values == null ? List.of() : values;
    }

    private record WikiChangeResult(
            Map<String, Long> wikiIdsByRef,
            Set<Long> affectedWikiIds,
            Set<Long> deletedWikiIds
    ) {
    }
}
