package com.ajt.backend.domain.schedule.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ajt.backend.domain.department.Department;
import com.ajt.backend.domain.department.DepartmentRepository;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.member.Role;
import com.ajt.backend.domain.schedule.api.ScheduleCreateRequest;
import com.ajt.backend.domain.schedule.api.ScheduleCreateResponse;
import com.ajt.backend.domain.schedule.api.ScheduleDetailResponse;
import com.ajt.backend.domain.schedule.api.ScheduleListResponse;
import com.ajt.backend.domain.schedule.api.ScheduleUpdateRequest;
import com.ajt.backend.domain.schedule.model.Schedule;
import com.ajt.backend.domain.schedule.model.ScheduleVisibility;
import com.ajt.backend.domain.schedule.repository.ScheduleRepository;
import com.ajt.backend.domain.space.SpaceMember;
import com.ajt.backend.domain.space.SpaceMemberRepository;
import com.ajt.backend.domain.space.SpaceRole;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.time.Instant;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "ajt.local-data.enabled=false"
})
@Transactional
@DisplayName("일정 서비스")
class ScheduleServiceTest {

    private static final Instant START = Instant.parse("2026-08-03T01:00:00Z");
    private static final Instant END = Instant.parse("2026-08-03T03:00:00Z");
    private static final Instant OUT_START = Instant.parse("2026-09-10T01:00:00Z");
    private static final Instant OUT_END = Instant.parse("2026-09-10T03:00:00Z");
    private static final String FROM = "2026-08-01";
    private static final String TO = "2026-08-31";

    private final ScheduleService scheduleService;
    private final ScheduleRepository scheduleRepository;
    private final MemberRepository memberRepository;
    private final DepartmentRepository departmentRepository;
    private final WikiScopeRepository spaceRepository;
    private final SpaceMemberRepository spaceMemberRepository;

    @Autowired
    ScheduleServiceTest(
            ScheduleService scheduleService,
            ScheduleRepository scheduleRepository,
            MemberRepository memberRepository,
            DepartmentRepository departmentRepository,
            WikiScopeRepository spaceRepository,
            SpaceMemberRepository spaceMemberRepository
    ) {
        this.scheduleService = scheduleService;
        this.scheduleRepository = scheduleRepository;
        this.memberRepository = memberRepository;
        this.departmentRepository = departmentRepository;
        this.spaceRepository = spaceRepository;
        this.spaceMemberRepository = spaceMemberRepository;
    }

    @Test
    @DisplayName("사원은 personal 일정을 생성하면 즉시 approved 상태가 된다")
    void employeeCreatesPersonalSchedule() {
        Member employee = memberRepository.save(employee(departmentRepository.save(new Department("개발부"))));

        ScheduleCreateResponse response = scheduleService.create(
                authOf(employee),
                new ScheduleCreateRequest("개인 일정", "내용", "본인", "본사",
                        "personal", List.of(), START, END));

        assertThat(response.status()).isEqualTo("approved");
        assertThat(response.visibilityType()).isEqualTo("personal");
        assertThat(response.ownerId()).isEqualTo(String.valueOf(employee.getId()));
        assertThat(response.scopeKeys()).isEmpty();
    }

    @Test
    @DisplayName("공간 관리자는 관리하는 공간들에 함께 일정을 공개한다")
    void managerCreatesScheduleForManagedSpaces() {
        Member manager = member("mgr@ajt.com");
        String dev = space("개발", manager, SpaceRole.MANAGER);
        String launch = space("출시", manager, SpaceRole.MANAGER);

        ScheduleCreateResponse response = scheduleService.create(
                authOf(manager), spaceSchedule(dev, launch, dev));

        assertThat(response.status()).isEqualTo("approved");
        assertThat(response.visibilityType()).isEqualTo("space");
        assertThat(response.scopeKeys()).containsExactlyInAnyOrder(dev, launch);
    }

    @Test
    @DisplayName("관리하지 않는 공간이 하나라도 섞이면 공개할 수 없다")
    void cannotPublishToSpaceNotManaged() {
        Member manager = member("mgr@ajt.com");
        String managed = space("개발", manager, SpaceRole.MANAGER);
        String joined = space("인사", manager, SpaceRole.MEMBER);

        for (ScheduleCreateRequest request : List.of(
                spaceSchedule(joined), spaceSchedule(managed, joined), spaceSchedule(managed, "S없는공간"))) {
            assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED, () -> scheduleService.create(authOf(manager), request));
        }
    }

    @Test
    @DisplayName("전체 공개 일정은 최고관리자만 만든다")
    void onlySuperAdminCreatesCompanyWideSchedule() {
        Member manager = member("mgr@ajt.com");
        space("개발", manager, SpaceRole.MANAGER);
        Member superAdmin = memberRepository.save(admin(departmentRepository.save(new Department("본사"))));
        ScheduleCreateRequest request = new ScheduleCreateRequest(
                "전사 공지", null, null, null, "all", List.of(), START, END);

        assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED, () -> scheduleService.create(authOf(manager), request));
        assertThat(scheduleService.create(authOf(superAdmin), request).visibilityType()).isEqualTo("all");
    }

    @Test
    @DisplayName("공간을 지정하지 않은 공간 일정과, 공간을 지정한 전체·개인 일정은 400 이다")
    void rejectsMismatchedSpaces() {
        Member manager = member("mgr@ajt.com");
        String dev = space("개발", manager, SpaceRole.MANAGER);

        assertError(ErrorCode.INVALID_SCHEDULE, () -> scheduleService.create(authOf(manager), spaceSchedule()));
        assertError(ErrorCode.INVALID_SCHEDULE, () -> scheduleService.create(authOf(manager), spaceSchedule("ALL")));
        assertError(ErrorCode.INVALID_SCHEDULE, () -> scheduleService.create(authOf(manager),
                new ScheduleCreateRequest("개인", null, null, null, "personal", List.of(dev), START, END)));
    }

    @Test
    @DisplayName("여러 공간에 공개한 일정은 그중 한 공간의 관리자가 고치되, 다른 공간을 새로 더하지는 못한다")
    void anyManagerEditsSharedSchedule() {
        Member devManager = member("dev@ajt.com");
        Member hrManager = member("hr@ajt.com");
        String dev = space("개발", devManager, SpaceRole.MANAGER);
        String hr = space("인사", hrManager, SpaceRole.MANAGER);
        String secret = space("경영", hrManager, SpaceRole.MANAGER);
        Schedule shared = scheduleRepository.save(scheduleIn(hrManager.getId(), "공동 워크숍", dev, hr));
        ScheduleUpdateRequest rename = new ScheduleUpdateRequest();
        rename.setTitle("공동 워크숍(변경)");
        ScheduleUpdateRequest widen = new ScheduleUpdateRequest();
        widen.setScopeKeys(List.of(dev, hr, secret));

        assertThat(scheduleService.update(authOf(devManager), shared.id(), rename).scopeKeys())
                .containsExactlyInAnyOrder(dev, hr);
        assertError(ErrorCode.ADMIN_PERMISSION_REQUIRED,
                () -> scheduleService.update(authOf(devManager), shared.id(), widen));
    }

    @Test
    @DisplayName("공간이 지워지면 다른 공간에도 공개한 일정만 남는다")
    void removingSpaceKeepsSharedSchedules() {
        Member manager = member("mgr@ajt.com");
        String dev = space("개발", manager, SpaceRole.MANAGER);
        String hr = space("인사", manager, SpaceRole.MANAGER);
        long only = scheduleRepository.save(scheduleIn(manager.getId(), "개발만", dev)).id();
        long shared = scheduleRepository.save(scheduleIn(manager.getId(), "함께", dev, hr)).id();

        scheduleService.removeSpace(dev);

        assertThat(scheduleRepository.findById(only)).isEmpty();
        assertThat(scheduleRepository.findById(shared).orElseThrow().scopeKeys()).containsExactly(hr);
    }

    @Test
    @DisplayName("종료 시각이 시작 시각보다 빠르면 400으로 거절한다")
    void rejectsInvalidPeriod() {
        Member employee = memberRepository.save(employee(departmentRepository.save(new Department("개발부"))));

        assertThatThrownBy(() -> scheduleService.create(
                authOf(employee),
                new ScheduleCreateRequest("개인 일정", null, null, null,
                        "personal", List.of(), END, START)))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.INVALID_SCHEDULE);
    }

    @Test
    @DisplayName("상세 조회에서 존재하지 않는 일정은 404다")
    void detailRejectsMissingSchedule() {
        Member employee = memberRepository.save(employee(departmentRepository.save(new Department("개발부"))));

        assertThatThrownBy(() -> scheduleService.getDetail(authOf(employee), 999999L))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.SCHEDULE_NOT_FOUND);
    }

    @Test
    @DisplayName("사원은 본인 personal 일정 상세를 조회할 수 있다")
    void employeeViewsOwnPersonalSchedule() {
        Member employee = memberRepository.save(employee(departmentRepository.save(new Department("개발부"))));
        Schedule schedule = scheduleRepository.save(Schedule.create(
                employee.getId(), "개인 일정", null, null, null,
                ScheduleVisibility.PERSONAL, START, END));

        ScheduleDetailResponse response = scheduleService.getDetail(authOf(employee), schedule.id());

        assertThat(response.scheduleId()).isEqualTo(String.valueOf(schedule.id()));
        assertThat(response.sourceDocument()).isNull();
    }

    @Test
    @DisplayName("사원은 다른 사람의 personal 일정을 404로 볼 수 없다")
    void employeeCannotViewOthersPersonalSchedule() {
        Department dev = departmentRepository.save(new Department("개발부"));
        Member owner = memberRepository.save(employee(dev));
        Member other = memberRepository.save(employeeWithEmail(dev, "other@ajt.com"));
        Schedule schedule = scheduleRepository.save(Schedule.create(
                owner.getId(), "개인 일정", null, null, null,
                ScheduleVisibility.PERSONAL, START, END));

        assertThatThrownBy(() -> scheduleService.getDetail(authOf(other), schedule.id()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.SCHEDULE_NOT_FOUND);
    }

    @Test
    @DisplayName("사원은 draft 일정을 404로 볼 수 없고 관리자는 조회할 수 있다")
    void draftVisibleOnlyToAdmin() {
        Department dev = departmentRepository.save(new Department("개발부"));
        Member employee = memberRepository.save(employee(dev));
        Member admin = memberRepository.save(admin(dev, "admin@ajt.com"));
        Schedule draft = scheduleRepository.save(Schedule.draft(
                admin.getId(), "추출 일정", null, null, null,
                ScheduleVisibility.ALL, START, END));

        assertThatThrownBy(() -> scheduleService.getDetail(authOf(employee), draft.id()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.SCHEDULE_NOT_FOUND);
        assertThat(scheduleService.getDetail(authOf(admin), draft.id()).status()).isEqualTo("draft");
    }

    @Test
    @DisplayName("목록: 승인된 전체·들어가 있는 공간·본인 개인 일정만 조회한다")
    void listReturnsOnlyVisibleApproved() {
        Member reader = member("reader@ajt.com");
        Member writer = member("writer@ajt.com");
        String joined = space("개발", reader, SpaceRole.MEMBER);
        String other = space("기획", writer, SpaceRole.MANAGER);

        scheduleRepository.save(Schedule.create(writer.getId(), "전체 공지", null, null, null,
                ScheduleVisibility.ALL, START, END));
        scheduleRepository.save(scheduleIn(writer.getId(), "개발 회의", joined));
        scheduleRepository.save(scheduleIn(writer.getId(), "기획 회의", other));
        scheduleRepository.save(Schedule.create(reader.getId(), "내 개인", null, null, null,
                ScheduleVisibility.PERSONAL, START, END));
        scheduleRepository.save(Schedule.create(writer.getId(), "남 개인", null, null, null,
                ScheduleVisibility.PERSONAL, START, END));
        scheduleRepository.save(Schedule.draft(writer.getId(), "초안 공지", null, null, null,
                ScheduleVisibility.ALL, START, END));

        ScheduleListResponse response = scheduleService.list(authOf(reader), FROM, TO, null, null, null);

        assertThat(response.items()).extracting(ScheduleListResponse.Item::title)
                .containsExactlyInAnyOrder("전체 공지", "개발 회의", "내 개인");
    }

    @Test
    @DisplayName("목록: 공간 관리자는 자기 공간의 초안만 보고 다른 공간과 전체 공개의 초안은 보지 못한다")
    void managerSeesDraftsOfOwnSpaceOnly() {
        Member manager = member("mgr@ajt.com");
        Member writer = member("writer@ajt.com");
        String managed = space("개발", manager, SpaceRole.MANAGER);
        String joined = space("기획", manager, SpaceRole.MEMBER);
        scheduleRepository.save(draftIn(writer.getId(), "개발 초안", managed));
        scheduleRepository.save(draftIn(writer.getId(), "기획 초안", joined));
        scheduleRepository.save(Schedule.draft(writer.getId(), "전체 초안", null, null, null,
                ScheduleVisibility.ALL, START, END));

        ScheduleListResponse response = scheduleService.list(authOf(manager), null, null, "draft", null, null);

        assertThat(response.items()).extracting(ScheduleListResponse.Item::title).containsExactly("개발 초안");
    }

    @Test
    @DisplayName("목록: 일정을 고칠 수 있는 사람에게만 어느 파일에서 찾았는지 함께 준다(FR-SCH-006)")
    void listShowsSourceDocumentOnlyToManagers() {
        Member manager = member("mgr@ajt.com");
        Member reader = member("reader@ajt.com");
        String scopeKey = space("개발", manager, SpaceRole.MANAGER);
        join(scopeKey, reader, SpaceRole.MEMBER);
        Schedule extracted = scheduleIn(manager.getId(), "코드 리뷰 데이", scopeKey);
        extracted.linkSource("sg-1", "schedule-sources/sg-1/original/source.xlsx", "8월_일정.xlsx",
                "schedule-sources/sg-1/parsed/content.md");
        scheduleRepository.save(extracted);
        scheduleRepository.save(scheduleIn(manager.getId(), "손으로 넣은 회의", scopeKey));

        ScheduleListResponse managed = scheduleService.list(authOf(manager), FROM, TO, null, null, null);
        ScheduleListResponse read = scheduleService.list(authOf(reader), FROM, TO, null, null, null);

        assertThat(managed.items()).extracting(ScheduleListResponse.Item::title, item -> item.sourceDocument() == null
                        ? null : item.sourceDocument().originalFileName())
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("코드 리뷰 데이", "8월_일정.xlsx"),
                        org.assertj.core.groups.Tuple.tuple("손으로 넣은 회의", null));
        assertThat(managed.items()).filteredOn(item -> item.sourceDocument() != null)
                .singleElement()
                .satisfies(item -> assertThat(item.sourceDocument().sourceFileUrl())
                        .isEqualTo("/api/v1/schedules/%s/source-file".formatted(item.scheduleId())));
        assertThat(read.items()).extracting(ScheduleListResponse.Item::sourceDocument).containsOnlyNulls();
    }

    @Test
    @DisplayName("목록: 관리자는 draft 일정도 함께 조회한다")
    void listReturnsDraftForAdmin() {
        Department dev = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(admin(dev));
        scheduleRepository.save(Schedule.create(admin.getId(), "승인 공지", null, null, null,
                ScheduleVisibility.ALL, START, END));
        scheduleRepository.save(Schedule.draft(admin.getId(), "초안 공지", null, null, null,
                ScheduleVisibility.ALL, START, END));

        ScheduleListResponse response = scheduleService.list(authOf(admin), FROM, TO, null, null, null);

        assertThat(response.items()).extracting(ScheduleListResponse.Item::title)
                .containsExactlyInAnyOrder("승인 공지", "초안 공지");
    }

    @Test
    @DisplayName("목록: 관리자는 status=draft를 기간 없이 조회하면 전체 draft를 받는다(S15P11B106-146)")
    void listDraftWithoutRangeReturnsAllDraftsForAdmin() {
        Department dev = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(admin(dev));
        scheduleRepository.save(Schedule.create(admin.getId(), "승인 공지", null, null, null,
                ScheduleVisibility.ALL, START, END));
        scheduleRepository.save(Schedule.draft(admin.getId(), "초안 기간내", null, null, null,
                ScheduleVisibility.ALL, START, END));
        // 기간 필터가 없으므로 조회 기간(FROM~TO) 밖의 draft도 함께 반환되어야 한다.
        scheduleRepository.save(Schedule.draft(admin.getId(), "초안 기간밖", null, null, null,
                ScheduleVisibility.ALL, OUT_START, OUT_END));

        ScheduleListResponse response = scheduleService.list(authOf(admin), null, null, "draft", null, null);

        assertThat(response.items()).extracting(ScheduleListResponse.Item::title)
                .containsExactlyInAnyOrder("초안 기간내", "초안 기간밖");
    }

    @Test
    @DisplayName("목록: 관리자가 status=draft에 기간을 주면 기간 내 draft만 조회한다(S15P11B106-146)")
    void listDraftWithRangeFiltersByPeriodForAdmin() {
        Department dev = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(admin(dev));
        scheduleRepository.save(Schedule.draft(admin.getId(), "초안 기간내", null, null, null,
                ScheduleVisibility.ALL, START, END));
        scheduleRepository.save(Schedule.draft(admin.getId(), "초안 기간밖", null, null, null,
                ScheduleVisibility.ALL, OUT_START, OUT_END));

        ScheduleListResponse response = scheduleService.list(authOf(admin), FROM, TO, "draft", null, null);

        assertThat(response.items()).extracting(ScheduleListResponse.Item::title)
                .containsExactly("초안 기간내");
    }

    @Test
    @DisplayName("목록: status=approved는 기간이 없으면 기존처럼 400이다(S15P11B106-146)")
    void listApprovedWithoutRangeStillRejects() {
        Member admin = memberRepository.save(admin(departmentRepository.save(new Department("개발부"))));

        assertThatThrownBy(() -> scheduleService.list(authOf(admin), null, null, "approved", null, null))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.INVALID_SCHEDULE_RANGE);
    }

    @Test
    @DisplayName("목록: 사원이 status=draft를 기간 없이 조회해도 draft는 노출되지 않는다(빈 목록, S15P11B106-146)")
    void listDraftWithoutRangeHidesDraftFromEmployee() {
        Department dev = departmentRepository.save(new Department("개발부"));
        Member employee = memberRepository.save(employee(dev));
        Member admin = memberRepository.save(admin(dev, "admin@ajt.com"));
        scheduleRepository.save(Schedule.draft(admin.getId(), "초안 공지", null, null, null,
                ScheduleVisibility.ALL, START, END));

        ScheduleListResponse response = scheduleService.list(authOf(employee), null, null, "draft", null, null);

        assertThat(response.items()).isEmpty();
    }

    @Test
    @DisplayName("목록: 조회 기간을 벗어난 일정은 제외한다")
    void listExcludesOutOfRange() {
        Department dev = departmentRepository.save(new Department("개발부"));
        Member admin = memberRepository.save(admin(dev));
        scheduleRepository.save(Schedule.create(admin.getId(), "기간 내", null, null, null,
                ScheduleVisibility.ALL, START, END));
        scheduleRepository.save(Schedule.create(admin.getId(), "기간 밖", null, null, null,
                ScheduleVisibility.ALL, OUT_START, OUT_END));

        ScheduleListResponse response = scheduleService.list(authOf(admin), FROM, TO, null, null, null);

        assertThat(response.items()).extracting(ScheduleListResponse.Item::title)
                .containsExactly("기간 내");
    }

    @Test
    @DisplayName("목록: scopeKey 필터는 그 공간에 공개한 일정만 남긴다")
    void listFiltersBySpace() {
        Member member = member("member@ajt.com");
        String dev = space("개발", member, SpaceRole.MEMBER);
        String plan = space("기획", member, SpaceRole.MEMBER);
        scheduleRepository.save(scheduleIn(member.getId(), "개발 회의", dev));
        scheduleRepository.save(scheduleIn(member.getId(), "기획 회의", plan));

        ScheduleListResponse response = scheduleService.list(authOf(member), FROM, TO, null, null, dev);

        assertThat(response.items()).extracting(ScheduleListResponse.Item::title).containsExactly("개발 회의");
    }

    @Test
    @DisplayName("목록: 날짜는 회사 시간(한국)의 하루로 읽어, 첫날 아침 8시 일정이 빠지지 않는다")
    void listReadsDatesInCompanyTimeZone() {
        Member employee = memberRepository.save(employee(departmentRepository.save(new Department("개발부"))));
        // 8월 3일(월) 아침 8시 KST = 8월 2일 23시 UTC.
        scheduleRepository.save(Schedule.create(employee.getId(), "월요일 아침 회의", null, null, null,
                ScheduleVisibility.PERSONAL,
                Instant.parse("2026-08-02T23:00:00Z"), Instant.parse("2026-08-02T23:30:00Z")));
        // 8월 10일(다음 주 월) 아침 8시 KST = 8월 9일 23시 UTC. 이번 주(3~9일) 목록에 나오면 안 된다.
        scheduleRepository.save(Schedule.create(employee.getId(), "다음 주 아침 회의", null, null, null,
                ScheduleVisibility.PERSONAL,
                Instant.parse("2026-08-09T23:00:00Z"), Instant.parse("2026-08-09T23:30:00Z")));

        ScheduleListResponse week = scheduleService.list(
                authOf(employee), "2026-08-03", "2026-08-09", null, null, null);

        assertThat(week.items()).extracting(ScheduleListResponse.Item::title)
                .containsExactly("월요일 아침 회의");
    }

    @Test
    @DisplayName("목록: 시작일이 종료일보다 늦으면 400으로 거절한다")
    void listRejectsInvalidRange() {
        Member admin = memberRepository.save(admin(departmentRepository.save(new Department("개발부"))));

        assertThatThrownBy(() -> scheduleService.list(authOf(admin), TO, FROM, null, null, null))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.INVALID_SCHEDULE_RANGE);
    }

    @Test
    @DisplayName("목록: 조회 기간이 없으면 400으로 거절한다")
    void listRejectsMissingRange() {
        Member admin = memberRepository.save(admin(departmentRepository.save(new Department("개발부"))));

        assertThatThrownBy(() -> scheduleService.list(authOf(admin), null, null, null, null, null))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.INVALID_SCHEDULE_RANGE);
    }

    @Test
    @DisplayName("목록: 조회 기간이 1년을 초과하면 400으로 거절한다")
    void listRejectsRangeLongerThanOneYear() {
        Member admin = memberRepository.save(admin(departmentRepository.save(new Department("개발부"))));

        assertThatThrownBy(() -> scheduleService.list(
                        authOf(admin), "2026-01-01", "2027-01-02", null, null, null))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.INVALID_SCHEDULE_RANGE);
    }

    @Test
    @DisplayName("수정: 사원은 본인 personal 일정의 제목과 시간을 바꿀 수 있다")
    void updateOwnPersonalSchedule() {
        Member employee = memberRepository.save(employee(departmentRepository.save(new Department("개발부"))));
        Schedule schedule = scheduleRepository.save(Schedule.create(
                employee.getId(), "기존 제목", "기존", null, null,
                ScheduleVisibility.PERSONAL, START, END));
        ScheduleUpdateRequest request = new ScheduleUpdateRequest();
        request.setTitle("수정된 제목");

        ScheduleDetailResponse response = scheduleService.update(authOf(employee), schedule.id(), request);

        assertThat(response.title()).isEqualTo("수정된 제목");
        assertThat(response.status()).isEqualTo("approved");
    }

    @Test
    @DisplayName("수정: 최신 version(updatedAt)을 보내면 성공하고 응답에 최신 version이 담긴다(S15P11B106-87)")
    void updateWithMatchingTokenSucceeds() {
        Member employee = memberRepository.save(employee(departmentRepository.save(new Department("개발부"))));
        Schedule schedule = scheduleRepository.save(Schedule.create(
                employee.getId(), "기존 제목", "기존", null, null,
                ScheduleVisibility.PERSONAL, START, END));
        java.time.Instant token = schedule.updatedAt();
        ScheduleUpdateRequest request = new ScheduleUpdateRequest();
        request.setTitle("수정된 제목");
        request.setExpectedUpdatedAt(token);

        ScheduleDetailResponse response = scheduleService.update(authOf(employee), schedule.id(), request);

        assertThat(response.title()).isEqualTo("수정된 제목");
        assertThat(response.updatedAt()).isNotNull();
        assertThat(response.updatedAt()).isAfterOrEqualTo(token);
    }

    @Test
    @DisplayName("수정: 오래된 version(updatedAt)으로 수정하면 409로 거절한다(S15P11B106-87)")
    void updateWithStaleTokenReturnsConflict() {
        Member employee = memberRepository.save(employee(departmentRepository.save(new Department("개발부"))));
        Schedule schedule = scheduleRepository.save(Schedule.create(
                employee.getId(), "기존 제목", "기존", null, null,
                ScheduleVisibility.PERSONAL, START, END));
        ScheduleUpdateRequest request = new ScheduleUpdateRequest();
        request.setTitle("오래된 화면에서 저장");
        // 클라이언트가 들고 있던 version이 현재 값보다 과거라면(=사이에 누군가 저장) 덮어쓰기를 막는다.
        request.setExpectedUpdatedAt(schedule.updatedAt().minusSeconds(60));

        assertThatThrownBy(() -> scheduleService.update(authOf(employee), schedule.id(), request))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.SCHEDULE_VERSION_CONFLICT);
    }

    @Test
    @DisplayName("수정: 같은 version으로 두 번 저장하면(같은 ms여도) 먼저가 이기고 나중은 409다(S15P11B106-87)")
    void firstSaveWinsSecondStaleSaveConflicts() {
        Member employee = memberRepository.save(employee(departmentRepository.save(new Department("개발부"))));
        Schedule schedule = scheduleRepository.save(Schedule.create(
                employee.getId(), "기존 제목", "기존", null, null,
                ScheduleVisibility.PERSONAL, START, END));
        java.time.Instant sharedToken = schedule.updatedAt();
        // P1 수정: @PreUpdate가 updatedAt을 단조 증가시키므로, 두 저장이 같은 밀리초 안에서 일어나도 토큰이 반드시
        //   올라간다. 따라서 슬립 없이도 나중의 오래된 토큰 저장은 막힌다.

        // A(먼저): 최신 토큰으로 저장 성공 → version이 올라간다
        ScheduleUpdateRequest first = new ScheduleUpdateRequest();
        first.setTitle("A가 먼저 저장");
        first.setExpectedUpdatedAt(sharedToken);
        scheduleService.update(authOf(employee), schedule.id(), first);

        // B(나중, 오래된 화면): 같은(이제는 오래된) 토큰으로 저장 시도 → 409
        ScheduleUpdateRequest second = new ScheduleUpdateRequest();
        second.setTitle("B가 오래된 화면으로 저장");
        second.setExpectedUpdatedAt(sharedToken);

        assertThatThrownBy(() -> scheduleService.update(authOf(employee), schedule.id(), second))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.SCHEDULE_VERSION_CONFLICT);
        // 먼저 저장한 A의 내용이 유지된다
        assertThat(scheduleRepository.findById(schedule.id()).orElseThrow().title()).isEqualTo("A가 먼저 저장");
    }

    @Test
    @DisplayName("수정: 사원이 남의 personal 일정을 수정하려 하면 존재를 숨기기 위해 404다")
    void updateOthersScheduleRejected() {
        Department dev = departmentRepository.save(new Department("개발부"));
        Member owner = memberRepository.save(employee(dev));
        Member other = memberRepository.save(employeeWithEmail(dev, "other@ajt.com"));
        Schedule schedule = scheduleRepository.save(Schedule.create(
                owner.getId(), "개인", null, null, null, ScheduleVisibility.PERSONAL, START, END));
        ScheduleUpdateRequest request = new ScheduleUpdateRequest();
        request.setTitle("침범");

        assertThatThrownBy(() -> scheduleService.update(authOf(other), schedule.id(), request))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.SCHEDULE_NOT_FOUND);
    }

    @Test
    @DisplayName("수정: 사원이 개인 일정을 all로 승격하려 하면 관리자 권한 오류다")
    void updateEscalateVisibilityRejected() {
        Member employee = memberRepository.save(employee(departmentRepository.save(new Department("개발부"))));
        Schedule schedule = scheduleRepository.save(Schedule.create(
                employee.getId(), "개인", null, null, null, ScheduleVisibility.PERSONAL, START, END));
        ScheduleUpdateRequest request = new ScheduleUpdateRequest();
        request.setVisibilityType("all");

        assertThatThrownBy(() -> scheduleService.update(authOf(employee), schedule.id(), request))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.ADMIN_PERMISSION_REQUIRED);
    }

    @Test
    @DisplayName("승인: 관리자가 draft를 승인하면 approved가 된다")
    void approveDraftAsAdmin() {
        Member admin = memberRepository.save(admin(departmentRepository.save(new Department("개발부"))));
        Schedule draft = scheduleRepository.save(Schedule.draft(
                admin.getId(), "초안", null, null, null, ScheduleVisibility.ALL, START, END));

        ScheduleDetailResponse response = scheduleService.approve(authOf(admin), draft.id(), null);

        assertThat(response.status()).isEqualTo("approved");
    }

    @Test
    @DisplayName("승인: 이미 approved인 일정을 승인하면 409다")
    void approveNonDraftRejected() {
        Member admin = memberRepository.save(admin(departmentRepository.save(new Department("개발부"))));
        Schedule approved = scheduleRepository.save(Schedule.create(
                admin.getId(), "승인됨", null, null, null, ScheduleVisibility.ALL, START, END));

        assertThatThrownBy(() -> scheduleService.approve(authOf(admin), approved.id(), null))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.INVALID_SCHEDULE_STATUS);
    }

    @Test
    @DisplayName("승인: 초안을 볼 수 없는 사람에게는 404 다")
    void approveByOutsiderLooksAbsent() {
        Member manager = member("mgr@ajt.com");
        Member reader = member("reader@ajt.com");
        String dev = space("개발", manager, SpaceRole.MANAGER);
        join(dev, reader, SpaceRole.MEMBER);
        Schedule draft = scheduleRepository.save(draftIn(manager.getId(), "초안", dev));

        assertError(ErrorCode.SCHEDULE_NOT_FOUND, () -> scheduleService.approve(authOf(reader), draft.id(), null));
        assertThat(scheduleService.approve(authOf(manager), draft.id(), null).status()).isEqualTo("approved");
        assertThat(scheduleService.getDetail(authOf(reader), draft.id()).title()).isEqualTo("초안");
    }

    @Test
    @DisplayName("상세: 관리자도 타인의 personal 일정은 404로 볼 수 없다")
    void adminCannotViewOthersPersonalSchedule() {
        Department dev = departmentRepository.save(new Department("개발부"));
        Member employee = memberRepository.save(employee(dev));
        Member admin = memberRepository.save(admin(dev, "admin@ajt.com"));
        Schedule personal = scheduleRepository.save(Schedule.create(
                employee.getId(), "사원 개인", null, null, null, ScheduleVisibility.PERSONAL, START, END));

        assertThatThrownBy(() -> scheduleService.getDetail(authOf(admin), personal.id()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.SCHEDULE_NOT_FOUND);
    }

    @Test
    @DisplayName("삭제: 관리자도 타인의 personal 일정을 삭제하려 하면 존재를 숨기기 위해 404다")
    void adminCannotDeleteOthersPersonalSchedule() {
        Department dev = departmentRepository.save(new Department("개발부"));
        Member employee = memberRepository.save(employee(dev));
        Member admin = memberRepository.save(admin(dev, "admin@ajt.com"));
        Schedule personal = scheduleRepository.save(Schedule.create(
                employee.getId(), "사원 개인", null, null, null, ScheduleVisibility.PERSONAL, START, END));

        assertThatThrownBy(() -> scheduleService.delete(authOf(admin), personal.id()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.SCHEDULE_NOT_FOUND);
    }

    @Test
    @DisplayName("목록: 관리자도 타인의 personal 일정은 목록에서 제외된다")
    void listExcludesOthersPersonalForAdmin() {
        Department dev = departmentRepository.save(new Department("개발부"));
        Member employee = memberRepository.save(employee(dev));
        Member admin = memberRepository.save(admin(dev, "admin@ajt.com"));
        scheduleRepository.save(Schedule.create(admin.getId(), "전체 공지", null, null, null,
                ScheduleVisibility.ALL, START, END));
        scheduleRepository.save(Schedule.create(employee.getId(), "사원 개인", null, null, null,
                ScheduleVisibility.PERSONAL, START, END));

        ScheduleListResponse response = scheduleService.list(authOf(admin), FROM, TO, null, null, null);

        assertThat(response.items()).extracting(ScheduleListResponse.Item::title)
                .containsExactly("전체 공지");
    }

    @Test
    @DisplayName("삭제: 사원이 본인 personal 일정을 삭제하면 제거된다")
    void deleteOwnPersonalSchedule() {
        Member employee = memberRepository.save(employee(departmentRepository.save(new Department("개발부"))));
        Schedule schedule = scheduleRepository.save(Schedule.create(
                employee.getId(), "개인", null, null, null, ScheduleVisibility.PERSONAL, START, END));

        scheduleService.delete(authOf(employee), schedule.id());

        assertThat(scheduleRepository.existsById(schedule.id())).isFalse();
    }

    @Test
    @DisplayName("삭제: 존재하지 않는 일정은 404다")
    void deleteMissingSchedule() {
        Member admin = memberRepository.save(admin(departmentRepository.save(new Department("개발부"))));

        assertThatThrownBy(() -> scheduleService.delete(authOf(admin), 999999L))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.SCHEDULE_NOT_FOUND);
    }

    @Test
    @DisplayName("원본조회: 원본문서가 없는 일정은 404다")
    void sourceFileMissingReturns404() {
        Member admin = memberRepository.save(admin(departmentRepository.save(new Department("개발부"))));
        Schedule schedule = scheduleRepository.save(Schedule.create(
                admin.getId(), "수동 일정", null, null, null, ScheduleVisibility.ALL, START, END));

        assertThatThrownBy(() -> scheduleService.getSourceFile(authOf(admin), schedule.id()))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.SCHEDULE_NOT_FOUND);
    }

    private Member member(String email) {
        Department department = departmentRepository.save(new Department("부서 " + email));
        return memberRepository.save(employeeWithEmail(department, email));
    }

    private String space(String name, Member member, SpaceRole role) {
        String scopeKey = spaceRepository.save(WikiScope.create(name)).scopeKey();
        join(scopeKey, member, role);
        return scopeKey;
    }

    private void join(String scopeKey, Member member, SpaceRole role) {
        spaceMemberRepository.saveAndFlush(SpaceMember.of(scopeKey, member.getId(), role));
    }

    private static ScheduleCreateRequest spaceSchedule(String... scopeKeys) {
        return new ScheduleCreateRequest("회의", null, null, null, "space", List.of(scopeKeys), START, END);
    }

    private static Schedule scheduleIn(long authorId, String title, String... scopeKeys) {
        Schedule schedule = Schedule.create(authorId, title, null, null, null, ScheduleVisibility.SPACE, START, END);
        schedule.publishTo(List.of(scopeKeys));
        return schedule;
    }

    private static Schedule draftIn(long authorId, String title, String scopeKey) {
        Schedule schedule = Schedule.draft(authorId, title, null, null, null, ScheduleVisibility.SPACE, START, END);
        schedule.publishTo(List.of(scopeKey));
        return schedule;
    }

    private static void assertError(ErrorCode code, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                exception -> assertThat(exception.errorCode()).isEqualTo(code));
    }

    private AuthenticatedMember authOf(Member member) {
        return new AuthenticatedMember(member.getId(), member.getEmail(), member.getRole());
    }

    private Member employee(Department department) {
        return employeeWithEmail(department, "employee@ajt.com");
    }

    private Member employeeWithEmail(Department department, String email) {
        return Member.approvedMember(department, email, "홍길동", "hashed-password", employeeNo(email));
    }

    private Member admin(Department department) {
        return admin(department, "admin@ajt.com");
    }

    private Member admin(Department department, String email) {
        return Member.approved(department, email, "관리자", "hashed-password", employeeNo(email), Role.SUPER_ADMIN);
    }

    private String employeeNo(String email) {
        return "AJT-2026-" + Math.abs(email.hashCode() % 100000);
    }
}
