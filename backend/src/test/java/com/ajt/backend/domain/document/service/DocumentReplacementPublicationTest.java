package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.domain.space.TestSpaces;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ajt.backend.domain.department.Department;
import com.ajt.backend.domain.department.DepartmentRepository;
import com.ajt.backend.domain.document.model.AiJob;
import com.ajt.backend.domain.document.model.AiJobStatus;
import com.ajt.backend.domain.document.model.Document;
import com.ajt.backend.domain.document.model.DocumentCategory;
import com.ajt.backend.domain.document.model.DocumentStatus;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.DocumentCategoryRepository;
import com.ajt.backend.domain.document.repository.DocumentRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.document.storage.DocumentFileStorage;
import com.ajt.backend.domain.wiki.model.Wiki;
import com.ajt.backend.domain.wiki.model.WikiCategory;
import com.ajt.backend.domain.wiki.repository.WikiCategoryRepository;
import com.ajt.backend.domain.wiki.repository.WikiRepository;
import com.ajt.backend.domain.wiki.repository.WikiSearchChunkRepository;
import com.ajt.backend.domain.wiki.service.InternalWikiQueryService;
import com.ajt.backend.domain.wiki.storage.WikiFileStorage;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.ai.client.AiClientException;
import com.ajt.backend.global.ai.client.AiClientFailureType;
import com.ajt.backend.global.ai.client.SourceParseResponse;
import com.ajt.backend.global.ai.client.SourceType;
import com.ajt.backend.global.ai.client.WikiTransformationRequest;
import com.ajt.backend.global.ai.client.WikiTransformationResponse;
import com.ajt.backend.global.ai.client.WikiTransformationResponse.RelationChange;
import com.ajt.backend.global.ai.client.WikiTransformationResponse.Evidence;
import com.ajt.backend.global.ai.client.WikiTransformationResponse.WikiChange;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop", "ajt.local-data.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:replacement-publication;MODE=PostgreSQL;DB_CLOSE_DELAY=-1"
})
class DocumentReplacementPublicationTest {

    @Autowired private DocumentManagementService management;
    @Autowired private DocumentParseWorker worker;
    @Autowired private AiJobQueue queue;
    @Autowired private DocumentRepository documents;
    @Autowired private AiJobRepository jobs;
    @Autowired private WikiScopeRepository scopes;
    @Autowired private WikiRepository wikis;
    @Autowired private WikiCategoryRepository categories;
    @Autowired private WikiSearchChunkRepository searchChunks;
    @Autowired private DocumentFileStorage sourceFiles;
    @Autowired private WikiFileStorage wikiFiles;
    @Autowired private InternalWikiQueryService internalWikiQuery;
    @Autowired private DepartmentRepository departments;
    @Autowired private MemberRepository members;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private DocumentCategoryRepository documentCategories;

    @MockitoBean private CurrentMemberProvider currentMember;
    @MockitoBean private SpaceAccessPolicy scopePolicy;
    @MockitoBean private DocumentParseJobLauncher launcher;
    @MockitoBean private AiClient aiClient;

    @DynamicPropertySource
    static void storageRoot(DynamicPropertyRegistry registry) {
        try {
            Path root = Files.createTempDirectory("ajt-replacement-test");
            registry.add("ajt.document.storage.root-path", root::toString);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    @Test
    void oldPublicationSurvivesRejectedWikiChangeAndRetryPublishesBoth() throws IOException {
        scopes.save(WikiScope.all());
        when(currentMember.currentMember()).thenReturn(new CurrentMember(10L));
        when(scopePolicy.resolve(10L)).thenReturn(TestSpaces.superAdmin());
        Document source = seedSource();
        Wiki wiki = seedWiki(source.id());
        String oldWikiPath = wiki.wikiPath();
        String wikiId = wiki.id().toString();
        WikiChange wikiChange = new WikiChange(
                "update", wikiId, null, null, null, "# 연차 규정\n5일 전 신청",
                List.of(new Evidence(source.id().toString(), "1", "연차", "5일 전 신청")));
        WikiTransformationResponse rejected = new WikiTransformationResponse(
                "잘못된 링크", List.of(), List.of(wikiChange), List.of(new RelationChange("add", wikiId, "999999")), List.of());
        WikiTransformationResponse accepted = new WikiTransformationResponse(
                "연차 개정", List.of(), List.of(wikiChange), List.of(), List.of());
        when(aiClient.parseSource(any())).thenReturn(new SourceParseResponse(
                "parse", SourceType.WIKI, source.id().toString(), "# 원본\n5일 전 신청", List.of()));
        Answer<WikiTransformationResponse> changedMeanwhile = invocation -> {
            WikiScope updated = scopes.findById("ALL").orElseThrow();
            updated.incrementScopeVersion();
            scopes.save(updated);
            return accepted;
        };
        // 위키가 계속 바뀌면 세 번까지 새 내용으로 다시 요청하고 그만둔다.
        when(aiClient.transformWiki(any()))
                .thenReturn(rejected)
                .thenAnswer(changedMeanwhile).thenAnswer(changedMeanwhile).thenAnswer(changedMeanwhile)
                .thenReturn(accepted);

        var replacement = management.replaceFile(source.id(), upload("new.md", "5일 전 신청"));
        AiJob first = jobs.findById(Long.parseLong(replacement.jobId())).orElseThrow();
        assertThat(downloaded(source.id())).isEqualTo("3일 전 신청");

        run(first);

        assertThat(jobs.findById(first.id()).orElseThrow().status()).isEqualTo(AiJobStatus.FAILED);
        assertThat(documents.findById(source.id()).orElseThrow().status()).isEqualTo(DocumentStatus.FAILED);
        assertThat(downloaded(source.id())).isEqualTo("3일 전 신청");
        assertThat(wikiFiles.readWikiMarkdown(wikis.findById(wiki.id()).orElseThrow().wikiPath())).contains("3일 전");
        assertThat(searchChunks.findAll()).noneMatch(chunk -> chunk.content().contains("5일 전"));

        var retry = management.retry(source.id());
        AiJob retried = jobs.findById(Long.parseLong(retry.jobId())).orElseThrow();
        assertThat(retried.workspacePath()).isEqualTo(first.workspacePath());
        run(retried);
        assertThat(jobs.findById(retried.id()).orElseThrow().status()).isEqualTo(AiJobStatus.FAILED);
        assertThat(jobs.findById(retried.id()).orElseThrow().failureReason()).contains("Wiki 공간이 변경");
        assertThat(downloaded(source.id())).isEqualTo("3일 전 신청");
        assertThat(wikis.findById(wiki.id()).orElseThrow().wikiPath()).isEqualTo(oldWikiPath);

        var finalRetry = management.retry(source.id());
        AiJob publishedJob = jobs.findById(Long.parseLong(finalRetry.jobId())).orElseThrow();
        assertThat(publishedJob.workspacePath()).isEqualTo(first.workspacePath());
        run(publishedJob);

        assertThat(downloaded(source.id())).isEqualTo("5일 전 신청");
        assertThat(management.downloadFile(source.id()).fileName()).isEqualTo("new.md");
        Wiki published = wikis.findById(wiki.id()).orElseThrow();
        assertThat(published.wikiPath()).isNotEqualTo(oldWikiPath);
        assertThat(published.logicalPath()).isEqualTo(oldWikiPath);
        assertThat(published.documentRefs()).containsExactly(source.id());
        assertThat(wikiFiles.readWikiMarkdown(published.wikiPath())).contains("5일 전");
        assertThat(wikiFiles.readWikiMarkdown(oldWikiPath)).contains("3일 전");
        assertThat(internalWikiQuery.index("ALL").indexMarkdown()).contains("pages/leave.md");
        assertThat(searchChunks.findAll()).anyMatch(chunk -> chunk.content().contains("5일 전"));
        assertThat(jobs.findById(publishedJob.id()).orElseThrow().status()).isEqualTo(AiJobStatus.COMPLETED);
        assertThat(documents.findById(source.id()).orElseThrow().status()).isEqualTo(DocumentStatus.COMPLETED);

        ArgumentCaptor<WikiTransformationRequest> requests = ArgumentCaptor.forClass(WikiTransformationRequest.class);
        verify(aiClient, times(5)).transformWiki(requests.capture());
        assertThat(requests.getAllValues()).allSatisfy(request -> {
            assertThat(request.removedParsedMarkdown()).contains("3일 전");
            assertThat(request.parsedMarkdown()).contains("5일 전");
            assertThat(request.replacementFileName()).isEqualTo("new.md");
        });
        verify(aiClient, times(1)).parseSource(any());
    }

    @Test
    @DisplayName("다른 사람이 다시 시도해 바뀐 파일이 반영되면 기록은 처음 바꾼 사람으로 남기고 다시 시도한 사람을 적는다")
    void retriedReplacementKeepsOriginalActor() throws IOException {
        if (!scopes.existsById("ALL")) {
            scopes.save(WikiScope.all());
        }
        Department company = departments.save(new Department("본사"));
        Member replacer = members.save(Member.approvedMember(company, "replacer@ajt.com", "김교체", "h", "AJT-R-1"));
        Member retrier = members.save(Member.approvedMember(company, "retrier@ajt.com", "이재시도", "h", "AJT-R-2"));
        when(scopePolicy.resolve(anyLong())).thenReturn(TestSpaces.superAdmin());
        // 공간에 들어간 자료라야 올린 사람이 아닌 관리자도 다시 시도할 수 있다.
        long categoryId = documentCategories.save(DocumentCategory.create("ALL", "규정", null)).id();
        Document source = seedSource();
        source.changeCategoryAndScope(categoryId, "ALL");
        documents.save(source);
        when(aiClient.parseSource(any())).thenReturn(new SourceParseResponse(
                "parse", SourceType.WIKI, source.id().toString(), "# 원본\n5일 전 신청", List.of()));
        when(aiClient.transformWiki(any()))
                .thenThrow(new AiClientException(AiClientFailureType.BAD_REQUEST, 400, null, "변환 실패", List.of(), null))
                .thenReturn(new WikiTransformationResponse("연차 개정", List.of(), List.of(), List.of(), List.of()));

        when(currentMember.currentMember()).thenReturn(new CurrentMember(replacer.getId()));
        AiJob first = jobs.findById(Long.parseLong(
                management.replaceFile(source.id(), upload("new.md", "5일 전 신청")).jobId())).orElseThrow();
        run(first);
        assertThat(jobs.findById(first.id()).orElseThrow().status()).isEqualTo(AiJobStatus.FAILED);

        when(currentMember.currentMember()).thenReturn(new CurrentMember(retrier.getId()));
        AiJob retried = jobs.findById(Long.parseLong(management.retry(source.id()).jobId())).orElseThrow();
        run(retried);
        assertThat(jobs.findById(retried.id()).orElseThrow().status()).isEqualTo(AiJobStatus.COMPLETED);

        assertThat(jdbc.queryForList("""
                select actor_id, actor_name, detail from activity_log
                where action = 'DOCUMENT_REPLACED' and actor_id in (?, ?)
                """, replacer.getId(), retrier.getId()))
                .singleElement().satisfies(log -> {
                    assertThat(((Number) log.get("ACTOR_ID")).longValue()).isEqualTo(replacer.getId());
                    assertThat(log.get("ACTOR_NAME")).isEqualTo("김교체");
                    assertThat((String) log.get("DETAIL")).contains("다시 시도: 이재시도 (retrier@ajt.com)");
                });
    }

    /** 작업자처럼 대기열에서 집어 처리합니다. */
    private void run(AiJob expected) {
        AiJob claimed = queue.claimNext().orElseThrow();
        assertThat(claimed.id()).isEqualTo(expected.id());
        worker.parse(claimed);
    }

    private Document seedSource() throws IOException {
        Document document = documents.save(Document.uploaded(10L, null, "ALL", "old.md", "pending", "text/markdown", 20).approveOnUpload());
        document.changeOriginalPath(sourceFiles.storeOriginal("ALL", document.id(), upload("old.md", "3일 전 신청")));
        document.startParsing();
        document.completeParsing(sourceFiles.storeParsedMarkdown("ALL", document.id(), "# 원본\n3일 전 신청"));
        document.completeProcessing(List.of());
        return documents.save(document);
    }

    private Wiki seedWiki(long documentId) throws IOException {
        WikiCategory category = categories.save(WikiCategory.create("ALL", "인사 규정", null));
        Wiki wiki = wikis.save(Wiki.create("ALL", category.id(), "연차 신청 안내"));
        wiki.assignStoragePath("wiki/ALL/pages/leave.md");
        wiki.changeContentHash("0".repeat(64));
        wiki.addDocumentRefs(List.of(documentId));
        wikiFiles.storeWikiMarkdown(wiki.wikiPath(), "# 연차 규정\n3일 전 신청");
        return wikis.save(wiki);
    }

    private String downloaded(long documentId) throws IOException {
        return management.downloadFile(documentId).resource().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static MockMultipartFile upload(String name, String text) {
        return new MockMultipartFile("file", name, "text/markdown", text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
