package com.ajt.backend.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

import com.ajt.backend.domain.department.*;
import com.ajt.backend.domain.document.model.*;
import com.ajt.backend.domain.document.repository.*;
import com.ajt.backend.domain.document.service.*;
import com.ajt.backend.domain.member.*;
import com.ajt.backend.domain.schedule.model.*;
import com.ajt.backend.domain.schedule.repository.ScheduleRepository;
import com.ajt.backend.domain.schedule.service.ScheduleService;
import com.ajt.backend.domain.space.*;
import com.ajt.backend.domain.wiki.model.*;
import com.ajt.backend.domain.wiki.repository.*;
import com.ajt.backend.domain.wiki.service.WikiQueryService;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.*;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

/**
 * 한 사람이 무엇을 볼 수 있고 무엇을 고칠 수 있는지를 서비스 전체로 확인합니다.
 *
 * <p>한 화면에서 막은 자료가 다른 화면에서 새기 쉬워, 도메인별 시험이 아니라 같은 사람이 여러 화면을 거치는
 * 흐름으로 본다. 규칙은 하나다 — 공간에 들어가 있으면 보고, 그 공간의 관리자면 고친다.
 */
@SpringBootTest(properties = {
        // 시작할 때 만드는 기본 부서가 다른 시험의 부서 수에 섞이지 않게 DB를 따로 쓴다.
        "spring.datasource.url=jdbc:h2:mem:data_access_boundary;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "ajt.local-data.enabled=false"
})
@Transactional
@DisplayName("자료 접근 권한")
class DataAccessBoundaryTest {
    @Autowired DepartmentRepository departmentRepo;
    @Autowired MemberRepository memberRepo;
    @Autowired WikiScopeRepository spaceRepo;
    @Autowired SpaceMemberRepository spaceMemberRepo;
    @Autowired DocumentCategoryRepository categoryRepo;
    @Autowired DocumentRepository documentRepo;
    @Autowired AiJobRepository jobRepo;
    @Autowired ScheduleRepository scheduleRepo;
    @Autowired WikiRepository wikiRepo;
    @Autowired WikiCategoryRepository wikiCategoryRepo;
    @Autowired DocumentManagementService documents;
    @Autowired DeletedDocumentService deletedDocuments;
    @Autowired AiJobQueryService jobQuery;
    @Autowired AiJobCancelService jobCancel;
    @Autowired AiJobStartService jobStart;
    @Autowired ScheduleService schedules;
    @Autowired WikiQueryService wikis;
    @MockitoBean CurrentMemberProvider current;
    @MockitoBean DocumentParseJobLauncher launcher;
    @MockitoBean com.ajt.backend.domain.document.storage.DocumentFileStorage documentStorage;
    @MockitoBean com.ajt.backend.domain.schedule.storage.ScheduleSourceFileStorage sourceStorage;
    @MockitoBean com.ajt.backend.domain.wiki.storage.WikiFileStorage wikiStorage;

    Member superAdmin, salesManager, salesMember, hrManager, outsider;
    String sales, hr;
    long allDoc, salesDoc, hrDoc, hrJob, allJob, salesWiki, hrWiki;

    @BeforeEach
    void seed() throws Exception {
        // 모두 같은 부서다. 부서가 아니라 공간으로만 갈리는지 본다.
        Department company = departmentRepo.save(new Department("본사"));
        superAdmin = memberRepo.save(Member.approved(company, "super@ajt.com", "최고관리자", "h", "AJT-2026-9999", Role.SUPER_ADMIN));
        salesManager = memberRepo.save(Member.approvedMember(company, "s@ajt.com", "영업관리자", "h", "AJT-2026-0001"));
        salesMember = memberRepo.save(Member.approvedMember(company, "e@ajt.com", "영업구성원", "h", "AJT-2026-0002"));
        hrManager = memberRepo.save(Member.approvedMember(company, "h@ajt.com", "인사관리자", "h", "AJT-2026-0003"));
        outsider = memberRepo.save(Member.approvedMember(company, "o@ajt.com", "아무공간도없음", "h", "AJT-2026-0004"));
        spaceRepo.save(WikiScope.all());
        sales = spaceRepo.save(WikiScope.create("영업")).scopeKey();
        hr = spaceRepo.save(WikiScope.create("인사")).scopeKey();
        join(sales, salesManager, SpaceRole.MANAGER);
        join(sales, salesMember, SpaceRole.MEMBER);
        join(hr, hrManager, SpaceRole.MANAGER);

        allDoc = document(superAdmin, WikiScope.ALL_KEY, "사내규정.md");
        salesDoc = document(salesManager, sales, "영업계획.md");
        hrDoc = document(hrManager, hr, "2026_연봉조정안.md");
        hrJob = jobRepo.save(AiJob.waiting(hrManager.getId(), hr, hr + "/jobs/1", List.of(hrDoc))).id();
        allJob = jobRepo.save(AiJob.waiting(superAdmin.getId(), "ALL", "ALL/jobs/1", List.of(allDoc))).id();
        salesWiki = wiki(sales, "영업 안내");
        hrWiki = wiki(hr, "연봉 안내");
        spaceMemberRepo.flush();
        given(documentStorage.load(anyString())).willReturn(new ByteArrayResource(new byte[]{1}));
        given(wikiStorage.readWikiMarkdown(any())).willReturn("# 본문");
    }

    void join(String space, Member member, SpaceRole role) {
        spaceMemberRepo.saveAndFlush(SpaceMember.of(space, member.getId(), role));
    }

    long document(Member uploader, String space, String name) {
        long category = categoryRepo.findAllByScopeKeyOrderByNameAsc(space).stream().findFirst()
                .orElseGet(() -> categoryRepo.save(DocumentCategory.create(space, "일반", null))).id();
        return documentRepo.save(Document.uploaded(uploader.getId(), category, space, name,
                "wiki/" + space + "/sources/" + name, "text/markdown", 1L).approveOnUpload()).id();
    }

    long wiki(String space, String title) {
        long category = wikiCategoryRepo.save(WikiCategory.create(space, "일반", null)).id();
        Wiki wiki = wikiRepo.save(Wiki.create(space, category, title));
        wiki.assignStoragePath();
        return wiki.id();
    }

    long schedule(Member author, ScheduleVisibility visibility, String... spaces) {
        Schedule schedule = Schedule.create(author.getId(), "일정", null, null, null, visibility,
                Instant.parse("2026-12-20T00:00:00Z"), Instant.parse("2026-12-20T01:00:00Z"));
        schedule.publishTo(List.of(spaces));
        return scheduleRepo.saveAndFlush(schedule).id();
    }

    AuthenticatedMember auth(Member member) {
        return new AuthenticatedMember(member.getId(), member.getEmail(), member.getRole());
    }

    void login(Member member) {
        given(current.currentMember()).willReturn(new CurrentMember(member.getId()));
    }

    String listedFiles() {
        return documents.findDocuments(1, 100, null, null, null, null, null, null, null, null, null, null, null).toString();
    }

    String listedWikis() {
        return wikis.findWikis(1, 100, null, null, null, null).toString();
    }

    void assertError(ErrorCode code, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                exception -> assertThat(exception.errorCode()).isEqualTo(code));
    }

    @Test @DisplayName("구성원은 들어가 있는 공간의 자료와 위키를 보지만 고치지 못한다")
    void memberReadsButDoesNotChange() {
        login(salesMember);
        assertThat(listedFiles()).contains("영업계획.md", "사내규정.md").doesNotContain("2026_연봉조정안.md");
        assertThat(listedWikis()).contains("영업 안내").doesNotContain("연봉 안내");
        assertThat(documents.getDocument(salesDoc)).isNotNull();
        assertThat(documents.downloadFile(salesDoc)).isNotNull();
        assertThat(wikis.getWiki(salesWiki)).isNotNull();
        assertError(ErrorCode.FORBIDDEN, () -> documents.delete(salesDoc));
        assertError(ErrorCode.FORBIDDEN, () -> documents.delete(allDoc));
    }

    @Test @DisplayName("위키는 제목뿐 아니라 요약에서도 찾되, 들어가 있지 않은 공간의 요약은 나오지 않는다")
    void findsWikisBySummaryWithinReadableSpaces() {
        wikiRepo.findById(salesWiki).orElseThrow().changeSummary("인센티브 지급 기준과 정산일");
        wikiRepo.findById(hrWiki).orElseThrow().changeSummary("인센티브 포함 총보상표");
        wikiRepo.flush();
        login(salesMember);
        assertThat(wikis.findWikis(1, 100, null, null, "인센티브", null).toString())
                .contains("영업 안내").doesNotContain("연봉 안내");
        assertThat(wikis.findWikis(1, 100, null, null, "영업", null).toString()).contains("영업 안내");
    }

    @Test @DisplayName("들어가 있지 않은 공간의 자료는 주소를 알아도 없는 것으로 보인다")
    void outsideSpaceLooksAbsent() {
        for (Member other : List.of(salesManager, salesMember, outsider)) {
            login(other);
            assertError(ErrorCode.NOT_FOUND, () -> documents.getDocument(hrDoc));
            assertError(ErrorCode.NOT_FOUND, () -> documents.downloadFile(hrDoc));
            assertError(ErrorCode.NOT_FOUND, () -> documents.delete(hrDoc));
            assertError(ErrorCode.WIKI_NOT_FOUND, () -> wikis.getWiki(hrWiki));
        }
    }

    @Test @DisplayName("최고관리자도 들어가지 않은 공간은 보지 못하고, 들어가면 보인다")
    void superAdminSeesOnlyJoinedSpaces() {
        login(superAdmin);
        assertThat(listedFiles()).contains("사내규정.md").doesNotContain("영업계획.md", "2026_연봉조정안.md");
        assertThat(listedWikis()).doesNotContain("연봉 안내");
        assertError(ErrorCode.NOT_FOUND, () -> documents.getDocument(hrDoc));
        assertError(ErrorCode.WIKI_NOT_FOUND, () -> wikis.getWiki(hrWiki));
        assertError(ErrorCode.AI_JOB_NOT_FOUND, () -> jobCancel.cancel(hrJob));
        long hrSchedule = schedule(hrManager, ScheduleVisibility.SPACE, hr);
        assertError(ErrorCode.SCHEDULE_NOT_FOUND, () -> schedules.getDetail(auth(superAdmin), hrSchedule));

        join(hr, superAdmin, SpaceRole.MEMBER);
        assertThat(documents.getDocument(hrDoc)).isNotNull();
        assertThat(schedules.getDetail(auth(superAdmin), hrSchedule)).isNotNull();
        assertError(ErrorCode.FORBIDDEN, () -> documents.delete(hrDoc));
    }

    @Test @DisplayName("공간에서 빠지면 바로 다음 요청부터 보이지 않는다")
    void leavingSpaceTakesEffectImmediately() {
        login(salesMember);
        assertThat(documents.getDocument(salesDoc)).isNotNull();
        spaceMemberRepo.delete(spaceMemberRepo.findByScopeKeyAndMemberId(sales, salesMember.getId()).orElseThrow());
        spaceMemberRepo.flush();
        assertError(ErrorCode.NOT_FOUND, () -> documents.getDocument(salesDoc));
        assertThat(listedFiles()).doesNotContain("영업계획.md");
    }

    @Test @DisplayName("공간 관리자는 그 공간의 자료를 누가 올렸든 지우고, 다른 공간은 건드리지 못한다")
    void managerChangesOwnSpaceOnly() {
        long byMember = document(salesMember, sales, "구성원이올린것.md");
        login(salesManager);
        documents.delete(byMember);
        assertThat(documentRepo.findById(byMember).orElseThrow().isDeleted()).isTrue();
        assertError(ErrorCode.NOT_FOUND, () -> documents.delete(hrDoc));
        assertError(ErrorCode.FORBIDDEN, () -> documents.delete(allDoc));
        assertThat(deletedDocuments.findDeleted().items()).extracting(item -> item.originalFileName())
                .containsExactly("구성원이올린것.md");

        login(hrManager);
        assertThat(deletedDocuments.findDeleted().items()).as("다른 공간에서 지운 자료는 보이지 않는다").isEmpty();
        assertError(ErrorCode.NOT_FOUND, () -> deletedDocuments.restore(byMember));
        login(salesMember);
        assertError(ErrorCode.FORBIDDEN, () -> deletedDocuments.findDeleted());
    }

    @Test @DisplayName("두 공간에 들어가 있으면 둘 다 보고, 관리하는 쪽만 고친다")
    void rolesAreCountedPerSpace() {
        jobRepo.deleteById(hrJob);
        join(sales, hrManager, SpaceRole.MEMBER);
        login(hrManager);
        assertThat(listedFiles()).contains("영업계획.md", "2026_연봉조정안.md");
        assertError(ErrorCode.FORBIDDEN, () -> documents.delete(salesDoc));
        documents.delete(hrDoc);
        assertThat(documentRepo.findById(hrDoc).orElseThrow().isDeleted()).isTrue();
    }

    @Test @DisplayName("전체 공개 자료는 누구나 보고 최고관리자만 지운다")
    void companyWideDocumentBelongsToSuperAdmin() {
        jobRepo.deleteById(allJob);
        for (Member anyone : List.of(outsider, salesManager, hrManager)) {
            login(anyone);
            assertThat(documents.getDocument(allDoc)).isNotNull();
            assertError(ErrorCode.FORBIDDEN, () -> documents.delete(allDoc));
        }
        login(superAdmin);
        documents.delete(allDoc);
        assertThat(documentRepo.findById(allDoc).orElseThrow().isDeleted()).isTrue();
    }

    @Test @DisplayName("분류하기 전에 올린 파일은 올린 사람에게만 보인다")
    void unclassifiedUploadIsPrivate() {
        long draft = documentRepo.save(Document.uploaded(hrManager.getId(), null, "ALL", "희망퇴직안.md",
                "wiki/ALL/sources/d.md", "text/markdown", 1L).approveOnUpload()).id();
        for (Member other : List.of(superAdmin, salesManager, salesMember, outsider)) {
            login(other);
            assertThat(listedFiles()).doesNotContain("희망퇴직안.md");
            assertError(ErrorCode.NOT_FOUND, () -> documents.getDocument(draft));
            assertError(ErrorCode.NOT_FOUND, () -> documents.downloadFile(draft));
        }
        login(hrManager);
        assertThat(listedFiles()).contains("희망퇴직안.md");
        assertThat(documents.getDocument(draft)).isNotNull();
    }

    @Test @DisplayName("올린 사람으로 골라도 볼 수 있는 자료 안에서만 좁혀진다")
    void uploaderFilterOnlyNarrows() {
        document(salesMember, sales, "내가올린것.md");
        login(salesMember);
        assertThat(filesUploadedBy(salesMember)).contains("내가올린것.md").doesNotContain("영업계획.md", "사내규정.md");
        assertThat(filesUploadedBy(hrManager)).doesNotContain("2026_연봉조정안.md");
    }

    String filesUploadedBy(Member uploader) {
        return documents.findDocuments(1, 100, null, null, null, null, null, null, null, null, null,
                uploader.getId(), null).toString();
    }

    @Test @DisplayName("AI 작업은 그 공간의 관리자만 보고 멈춘다")
    void jobsStayInsideManagedSpace() {
        login(salesManager);
        assertThat(jobQuery.listAiJobs(1, 20).items()).isEmpty();
        for (long job : List.of(hrJob, allJob)) {
            assertError(ErrorCode.AI_JOB_NOT_FOUND, () -> jobQuery.getAiJob(job));
            assertError(ErrorCode.AI_JOB_NOT_FOUND, () -> jobCancel.cancel(job));
            assertError(ErrorCode.AI_JOB_NOT_FOUND, () -> jobStart.start(job));
            assertThat(jobRepo.findById(job).orElseThrow().status()).isEqualTo(AiJobStatus.WAITING);
        }
        login(salesMember);
        assertError(ErrorCode.FORBIDDEN, () -> jobQuery.listAiJobs(1, 20));
        assertError(ErrorCode.FORBIDDEN, () -> jobQuery.getAiJob(hrJob));

        login(hrManager);
        assertThat(jobQuery.listAiJobs(1, 20).toString()).contains("2026_연봉조정안.md").doesNotContain("사내규정.md");
        jobCancel.cancel(hrJob);
        assertThat(jobRepo.findById(hrJob).orElseThrow().status()).isEqualTo(AiJobStatus.CANCELLED);

        login(superAdmin);
        assertThat(jobQuery.listAiJobs(1, 20).toString()).contains("사내규정.md").doesNotContain("2026_연봉조정안.md");
    }

    @Test @DisplayName("공간 일정은 들어가 있는 사람이 보고 관리자가 고치며, 원본 파일은 관리자만 받는다")
    void schedulesFollowSpaces() {
        long id = schedule(hrManager, ScheduleVisibility.SPACE, hr);
        Schedule linked = scheduleRepo.findById(id).orElseThrow();
        linked.linkSource("g1", "schedule/g1/o.xlsx", "면접일정.xlsx", "schedule/g1/p.md");
        scheduleRepo.flush();
        given(sourceStorage.load(any())).willReturn(new ByteArrayResource(new byte[]{1}));
        join(hr, salesMember, SpaceRole.MEMBER);

        assertThat(schedules.getDetail(auth(salesMember), id).sourceDocument()).isNull();
        assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED, () -> schedules.getSourceFile(auth(salesMember), id));
        assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED, () -> schedules.delete(auth(salesMember), id));
        for (Member other : List.of(salesManager, outsider, superAdmin)) {
            assertError(ErrorCode.SCHEDULE_NOT_FOUND, () -> schedules.getDetail(auth(other), id));
            assertError(ErrorCode.SCHEDULE_NOT_FOUND, () -> schedules.getSourceFile(auth(other), id));
        }
        assertThat(schedules.getDetail(auth(hrManager), id).sourceDocument().originalFileName())
                .isEqualTo("면접일정.xlsx");
        assertThat(schedules.getSourceFile(auth(hrManager), id)).isNotNull();
    }

    @Test @DisplayName("전체 공개 일정은 누구나 보고 최고관리자만 지운다")
    void companyWideScheduleBelongsToSuperAdmin() {
        long id = schedule(superAdmin, ScheduleVisibility.ALL);
        for (Member anyone : List.of(outsider, salesManager)) {
            assertThat(schedules.getDetail(auth(anyone), id)).isNotNull();
            assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED, () -> schedules.delete(auth(anyone), id));
        }
        schedules.delete(auth(superAdmin), id);
        assertThat(scheduleRepo.findById(id)).isEmpty();
    }
}
