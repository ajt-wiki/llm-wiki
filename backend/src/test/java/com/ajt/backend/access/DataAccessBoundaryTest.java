package com.ajt.backend.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;

import com.ajt.backend.domain.department.*;
import com.ajt.backend.domain.department.dto.*;
import com.ajt.backend.domain.document.model.*;
import com.ajt.backend.domain.document.repository.*;
import com.ajt.backend.domain.document.service.*;
import com.ajt.backend.domain.member.*;
import com.ajt.backend.domain.schedule.model.*;
import com.ajt.backend.domain.schedule.repository.ScheduleRepository;
import com.ajt.backend.domain.schedule.service.ScheduleService;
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
 * 역할마다 무엇을 볼 수 있고 무엇을 고칠 수 있는지를 서비스 전체로 확인합니다.
 *
 * <p>권한 검사가 서비스마다 흩어져 있어, 한 화면에서 막은 자료가 다른 화면에서 새기 쉽다. 그래서
 * 도메인별 시험이 아니라 한 사람이 여러 화면을 거치는 흐름으로 확인한다.
 */
@SpringBootTest(properties = {
        // 시작할 때 만드는 기본 부서가 다른 시험의 부서 수에 섞이지 않게 DB를 따로 쓴다.
        "spring.datasource.url=jdbc:h2:mem:data_access_boundary;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "ajt.local-data.enabled=false"
})
@Transactional
@DisplayName("자료 접근 권한")
class DataAccessBoundaryTest {
    @Autowired DepartmentService departments;
    @Autowired DepartmentRepository departmentRepo;
    @Autowired MemberRepository memberRepo;
    @Autowired WikiScopeRepository scopeRepo;
    @Autowired DocumentCategoryRepository categoryRepo;
    @Autowired DocumentRepository documentRepo;
    @Autowired AiJobRepository jobRepo;
    @Autowired ScheduleRepository scheduleRepo;
    @Autowired DocumentManagementService documents;
    @Autowired AiJobQueryService jobQuery;
    @Autowired AiJobCancelService jobCancel;
    @Autowired ScheduleService schedules;
    @Autowired AiJobStartService jobStart;
    @MockitoBean CurrentMemberProvider current;
    @MockitoBean DocumentParseJobLauncher launcher;
    @MockitoBean com.ajt.backend.domain.document.storage.DocumentFileStorage documentStorage;
    @MockitoBean com.ajt.backend.domain.schedule.storage.ScheduleSourceFileStorage sourceStorage;

    Department sales, hr;
    Member superAdmin, salesManager, hrManager, salesEmployee, plainAdmin;
    long hrDoc, salesDoc, allDoc, hrJob, allJob;

    @BeforeEach
    void seed() {
        sales = departmentRepo.save(new Department("영업부"));
        hr = departmentRepo.save(new Department("인사부"));
        superAdmin = memberRepo.save(Member.approved(sales, "superadmin@ajt.com", "최고관리자", "h", "AJT-2026-9999", Role.ADMIN));
        salesManager = memberRepo.save(Member.approved(sales, "s@ajt.com", "영업부장", "h", "AJT-2026-0001", Role.ADMIN));
        hrManager = memberRepo.save(Member.approved(hr, "h@ajt.com", "인사부장", "h", "AJT-2026-0002", Role.ADMIN));
        plainAdmin = memberRepo.save(Member.approved(sales, "p@ajt.com", "담당없는관리자", "h", "AJT-2026-0003", Role.ADMIN));
        salesEmployee = memberRepo.save(Member.approvedEmployee(sales, "e@ajt.com", "영업사원", "h", "AJT-2026-0004"));
        sales.assignManager(salesManager);
        hr.assignManager(hrManager);
        scopeRepo.save(WikiScope.all());
        String dSales = scopeRepo.save(WikiScope.department(List.of(sales.getId()))).scopeKey();
        String dHr = scopeRepo.save(WikiScope.department(List.of(hr.getId()))).scopeKey();
        long cAll = categoryRepo.save(DocumentCategory.create("ALL", "공통", null)).id();
        long cSales = categoryRepo.save(DocumentCategory.create(dSales, "영업", null)).id();
        long cHr = categoryRepo.save(DocumentCategory.create(dHr, "인사", null)).id();
        allDoc = documentRepo.save(Document.uploaded(superAdmin.getId(), cAll, "ALL", "사내규정.md", "wiki/ALL/sources/a.md", "text/markdown", 1L)).id();
        salesDoc = documentRepo.save(Document.uploaded(salesManager.getId(), cSales, dSales, "영업계획.md", "wiki/x/s.md", "text/markdown", 1L)).id();
        hrDoc = documentRepo.save(Document.uploaded(hrManager.getId(), cHr, dHr, "2026_연봉조정안.md", "wiki/x/h.md", "text/markdown", 1L)).id();
        hrJob = jobRepo.save(AiJob.waiting(hrManager.getId(), dHr, dHr + "/jobs/1", List.of(hrDoc))).id();
        allJob = jobRepo.save(AiJob.waiting(superAdmin.getId(), "ALL", "ALL/jobs/1", List.of(allDoc))).id();
        departmentRepo.flush();
        given(documentStorage.load(anyString())).willReturn(new ByteArrayResource(new byte[]{1}));
    }

    AuthenticatedMember auth(Member m) { return new AuthenticatedMember(m.getId(), m.getEmail(), m.getRole()); }
    void login(Member m) {
        given(current.currentMember()).willReturn(new CurrentMember(m.getId(),
                m.getRole() == Role.ADMIN ? CurrentMemberRole.ADMIN : CurrentMemberRole.EMPLOYEE));
    }
    DepartmentUpdateRequest manager(Long id) {
        DepartmentUpdateRequest r = new DepartmentUpdateRequest();
        r.setManagerId(id == null ? null : String.valueOf(id));
        return r;
    }
    Schedule schedule(Member author, ScheduleVisibility v, List<Long> ids) {
        Schedule s = Schedule.create(author.getId(), "일정", null, null, null, v,
                Instant.parse("2026-12-20T00:00:00Z"), Instant.parse("2026-12-20T01:00:00Z"));
        s.replaceDepartments(ids);
        return s;
    }

    String listedFiles() {
        return documents.findDocuments(1, 100, null, null, null, null, null, null, null, null, null, null).toString();
    }

    void assertError(ErrorCode code, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                exception -> assertThat(exception.errorCode()).isEqualTo(code));
    }

    @Test @DisplayName("부서를 만들고 고치고 지우는 것은 최고관리자만 한다")
    void onlySuperAdminManagesDepartments() {
        login(salesManager);
        assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED,
                () -> departments.createDepartment(auth(salesManager), new DepartmentCreateRequest("새부서", null)));
        assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED,
                () -> departments.updateDepartment(auth(salesManager), sales.getId(), manager(null)));
        assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED,
                () -> departments.updateDepartment(auth(salesManager), hr.getId(), manager(salesManager.getId())));
        assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED,
                () -> departments.deleteDepartment(auth(salesManager), hr.getId()));
        assertError(ErrorCode.NOT_FOUND, () -> documents.getDocument(hrDoc));

        departments.updateDepartment(auth(superAdmin), hr.getId(), manager(null));
        assertThat(departmentRepo.findById(hr.getId()).orElseThrow().getManager()).isNull();
    }

    @Test @DisplayName("부서관리자는 다른 부서와 남이 시작한 전사 AI 작업을 보거나 멈추지 못한다")
    void jobsStayInsideManagedDepartment() {
        login(salesManager);
        assertThat(jobQuery.listAiJobs(1, 20).items()).isEmpty();
        for (long job : List.of(hrJob, allJob)) {
            assertError(ErrorCode.AI_JOB_NOT_FOUND, () -> jobQuery.getAiJob(job));
            assertError(ErrorCode.AI_JOB_NOT_FOUND, () -> jobCancel.cancel(job));
            assertError(ErrorCode.AI_JOB_NOT_FOUND, () -> jobStart.start(job));
            assertThat(jobRepo.findById(job).orElseThrow().status()).isEqualTo(AiJobStatus.WAITING);
        }

        login(hrManager);
        assertThat(jobQuery.listAiJobs(1, 20).toString()).contains("2026_연봉조정안.md").doesNotContain("사내규정.md");
        assertThat(jobQuery.getAiJob(hrJob)).isNotNull();

        login(superAdmin);
        assertThat(jobQuery.listAiJobs(1, 20).toString()).contains("2026_연봉조정안.md", "사내규정.md");
    }

    @Test @DisplayName("자기가 시작한 전사 AI 작업은 부서관리자도 보고 멈춘다")
    void requesterControlsOwnCompanyWideJob() {
        long own = jobRepo.save(AiJob.waiting(salesManager.getId(), "ALL", "ALL/jobs/2", List.of(allDoc))).id();
        login(salesManager);
        assertThat(jobQuery.listAiJobs(1, 20).items()).hasSize(1);
        assertThat(jobQuery.getAiJob(own)).isNotNull();
        jobCancel.cancel(own);
        assertThat(jobRepo.findById(own).orElseThrow().status()).isEqualTo(AiJobStatus.CANCELLED);
    }

    @Test @DisplayName("볼 수 없는 일정은 원본 파일도 받을 수 없다")
    void scheduleSourceFollowsScheduleVisibility() {
        Schedule s = schedule(hrManager, ScheduleVisibility.DEPARTMENT, List.of(hr.getId()));
        s.linkSource("g1", "schedule/g1/o.xlsx", "면접일정.xlsx", "schedule/g1/p.md");
        long id = scheduleRepo.saveAndFlush(s).id();
        given(sourceStorage.load(any())).willReturn(new ByteArrayResource(new byte[]{1}));
        assertError(ErrorCode.SCHEDULE_NOT_FOUND, () -> schedules.getSourceFile(auth(salesManager), id));
        assertThat(schedules.getSourceFile(auth(hrManager), id)).isNotNull();
    }

    @Test @DisplayName("전사 일정은 만든 사람과 최고관리자만 지운다")
    void companyWideScheduleBelongsToAuthor() {
        long bySuperAdmin = scheduleRepo.saveAndFlush(schedule(superAdmin, ScheduleVisibility.ALL, List.of())).id();
        long bySalesManager = scheduleRepo.saveAndFlush(schedule(salesManager, ScheduleVisibility.ALL, List.of())).id();
        for (Member other : List.of(plainAdmin, salesManager)) {
            assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED, () -> schedules.delete(auth(other), bySuperAdmin));
        }
        schedules.delete(auth(salesManager), bySalesManager);
        schedules.delete(auth(superAdmin), bySuperAdmin);
        scheduleRepo.flush();
        assertThat(scheduleRepo.findAllById(List.of(bySuperAdmin, bySalesManager))).isEmpty();
    }

    @Test @DisplayName("전사 문서는 올린 사람과 최고관리자만 지운다")
    void companyWideDocumentBelongsToUploader() {
        jobRepo.deleteById(allJob);
        long own = documentRepo.save(Document.uploaded(salesManager.getId(),
                documentRepo.findById(allDoc).orElseThrow().documentCategoryId(), "ALL", "영업공지.md",
                "wiki/ALL/sources/n.md", "text/markdown", 1L)).id();
        login(salesManager);
        assertThat(documents.getDocument(allDoc)).isNotNull();
        assertError(ErrorCode.FORBIDDEN, () -> documents.delete(allDoc));
        documents.delete(own);
        assertThat(documentRepo.findById(own)).isEmpty();
        login(superAdmin);
        documents.delete(allDoc);
        assertThat(documentRepo.findById(allDoc)).isEmpty();
    }

    @Test @DisplayName("사원은 목록에 보이는 문서를 열 수 있고, 안 보이는 문서는 열 수 없다")
    void employeeOpensWhatIsListed() {
        login(salesEmployee);
        assertThat(listedFiles()).contains("영업계획.md", "사내규정.md").doesNotContain("2026_연봉조정안.md");
        for (long readable : List.of(salesDoc, allDoc)) {
            assertThat(documents.getDocument(readable)).isNotNull();
            assertThat(documents.downloadFile(readable)).isNotNull();
        }
        assertError(ErrorCode.NOT_FOUND, () -> documents.getDocument(hrDoc));
        assertError(ErrorCode.NOT_FOUND, () -> documents.downloadFile(hrDoc));
        assertError(ErrorCode.FORBIDDEN, () -> documents.delete(salesDoc));
    }

    @Test @DisplayName("분류하기 전에 올린 파일은 올린 사람과 최고관리자에게만 보인다")
    void unclassifiedUploadIsPrivate() {
        long draft = documentRepo.save(Document.uploaded(superAdmin.getId(), null, "ALL", "희망퇴직안.md",
                "wiki/ALL/sources/d.md", "text/markdown", 1L)).id();
        for (Member other : List.of(salesEmployee, salesManager, plainAdmin)) {
            login(other);
            assertThat(listedFiles()).doesNotContain("희망퇴직안.md");
            assertError(ErrorCode.NOT_FOUND, () -> documents.getDocument(draft));
            assertError(ErrorCode.NOT_FOUND, () -> documents.downloadFile(draft));
        }
        login(superAdmin);
        assertThat(listedFiles()).contains("희망퇴직안.md");
        assertThat(documents.getDocument(draft)).isNotNull();
    }

    @Test @DisplayName("소속 부서와 담당 부서가 다르면 둘 다 보고, 담당 부서만 고친다")
    void homeAndManagedDepartmentsAreBothReadable() {
        jobRepo.deleteById(hrJob);
        hr.clearManager();
        departmentRepo.flush();
        hr.assignManager(plainAdmin);
        departmentRepo.flush();
        login(plainAdmin);
        assertThat(listedFiles()).contains("영업계획.md", "2026_연봉조정안.md");
        assertThat(documents.getDocument(salesDoc)).isNotNull();
        assertThat(documents.getDocument(hrDoc)).isNotNull();
        assertError(ErrorCode.FORBIDDEN, () -> documents.delete(salesDoc));
        documents.delete(hrDoc);
        assertThat(documentRepo.findById(hrDoc)).isEmpty();
    }

    @Test @DisplayName("담당 부서가 없는 관리자도 사원만큼은 자기 부서 일정을 본다")
    void adminSeesAtLeastWhatEmployeeSees() {
        long id = scheduleRepo.saveAndFlush(
                schedule(salesManager, ScheduleVisibility.DEPARTMENT, List.of(sales.getId()))).id();
        long hrOnly = scheduleRepo.saveAndFlush(
                schedule(hrManager, ScheduleVisibility.DEPARTMENT, List.of(hr.getId()))).id();
        for (Member member : List.of(salesEmployee, plainAdmin)) {
            assertThat(schedules.getDetail(auth(member), id)).isNotNull();
            assertError(ErrorCode.SCHEDULE_NOT_FOUND, () -> schedules.getDetail(auth(member), hrOnly));
        }
        assertError(ErrorCode.SCHEDULE_NOT_FOUND, () -> schedules.delete(auth(plainAdmin), id));
    }
}
