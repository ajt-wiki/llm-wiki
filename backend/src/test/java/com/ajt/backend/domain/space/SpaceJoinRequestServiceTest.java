package com.ajt.backend.domain.space;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.ajt.backend.domain.activity.ActivityLogService;
import com.ajt.backend.domain.department.Department;
import com.ajt.backend.domain.department.DepartmentRepository;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.member.MemberService;
import com.ajt.backend.domain.member.Role;
import com.ajt.backend.domain.member.dto.UserUpdateRequest;
import com.ajt.backend.domain.notice.NoticeService;
import com.ajt.backend.domain.space.dto.CompanySpaceResponse;
import com.ajt.backend.domain.space.dto.SpaceJoinRequestResponse;
import com.ajt.backend.domain.space.dto.SpaceManagerResponse;
import com.ajt.backend.domain.space.dto.SpaceResponse;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest(properties = "ajt.local-data.enabled=false")
@Transactional
@DisplayName("공간 찾기와 들어가기 요청")
class SpaceJoinRequestServiceTest {

    @Autowired private SpaceJoinRequestService joinRequests;
    @Autowired private SpaceService spaces;
    @Autowired private NoticeService notices;
    @Autowired private MemberService members;
    @Autowired private WikiScopeRepository spaceRepository;
    @Autowired private SpaceMemberRepository spaceMemberRepository;
    @Autowired private SpaceJoinRequestRepository requestRepository;
    @Autowired private DepartmentRepository departmentRepository;
    @Autowired private MemberRepository memberRepository;
    @Autowired private ActivityLogService activityLogs;

    private Department company;
    private Member superAdmin;
    private Member manager;
    private Member member;
    private Member outsider;
    private String sales;
    private String hr;

    @BeforeEach
    void seed() {
        company = departmentRepository.save(new Department("본사"));
        superAdmin = memberRepository.save(Member.approved(
                company, "super@ajt.com", "최고관리자", "h", "AJT-2026-9999", Role.SUPER_ADMIN));
        manager = person("manager", "김관리");
        member = person("member", "이구성");
        outsider = person("outsider", "박외부");
        spaceRepository.save(WikiScope.all());
        sales = spaces.create(auth(superAdmin), "영업").scopeKey();
        hr = spaces.create(auth(superAdmin), "인사").scopeKey();
        spaces.putMember(auth(superAdmin), sales, manager.getId(), SpaceRole.MANAGER);
        spaces.putMember(auth(superAdmin), sales, member.getId(), SpaceRole.MEMBER);
        spaces.putMember(auth(superAdmin), hr, manager.getId(), SpaceRole.MANAGER);
        // 만든 사람은 첫 관리자로 들어간다. 여기서는 들어가지 않은 최고관리자로 본다.
        spaces.removeMember(auth(superAdmin), sales, superAdmin.getId());
        spaces.removeMember(auth(superAdmin), hr, superAdmin.getId());
    }

    @Test
    @DisplayName("새 공간과 지금 있는 공간은 모두 다른 직원에게 보인다")
    void spacesAreVisibleByDefault() {
        assertThat(spaces.findSpaces(auth(manager)).items()).filteredOn(space -> !space.scopeKey().equals("ALL"))
                .extracting(SpaceResponse::name, SpaceResponse::hidden)
                .containsExactly(tuple("영업", false), tuple("인사", false));
        assertThat(spaceRepository.findById(sales).orElseThrow().isHidden()).isFalse();
    }

    @Test
    @DisplayName("공간 찾기에는 이름, 로그인할 수 있는 관리자, 인원, 내 상태만 나오고 전체 공개는 나오지 않는다")
    void directoryShowsOnlyWhatHelpsToAsk() {
        Member leaver = person("leaver", "최퇴사");
        spaces.putMember(auth(superAdmin), sales, leaver.getId(), SpaceRole.MANAGER);
        leaver.updateByAdmin(null, null, null, com.ajt.backend.domain.member.AccountStatus.INACTIVE);
        memberRepository.saveAndFlush(leaver);

        List<CompanySpaceResponse> found = joinRequests.findCompanySpaces(auth(outsider)).items();

        assertThat(found).extracting(CompanySpaceResponse::name, CompanySpaceResponse::memberCount,
                        CompanySpaceResponse::myStatus, CompanySpaceResponse::canRequest)
                .containsExactly(tuple("영업", 3L, "none", true), tuple("인사", 1L, "none", true));
        assertThat(found.getFirst().managers()).extracting(SpaceManagerResponse::name).containsExactly("김관리");
        assertThat(found.getFirst().myRequest()).isNull();
        assertThat(joinRequests.findCompanySpaces(auth(member)).items())
                .extracting(CompanySpaceResponse::name, CompanySpaceResponse::myStatus, CompanySpaceResponse::canRequest)
                .containsExactly(tuple("영업", "member", false), tuple("인사", "none", true));
    }

    @Test
    @DisplayName("관리자가 숨긴 공간은 들어가 있지 않은 사람의 공간 찾기에 나오지 않고 요청도 받지 않는다")
    void hiddenSpaceIsNotListed() {
        SpaceResponse changed = spaces.changeVisibility(auth(manager), hr, true);

        assertThat(changed.hidden()).isTrue();
        assertThat(joinRequests.findCompanySpaces(auth(outsider)).items())
                .extracting(CompanySpaceResponse::name).containsExactly("영업");
        assertThat(joinRequests.findCompanySpaces(auth(manager)).items())
                .extracting(CompanySpaceResponse::name).containsExactly("영업", "인사");
        assertError(ErrorCode.SPACE_NOT_FOUND, () -> joinRequests.request(auth(outsider), hr, null));
        assertThat(activityLogs.find(auth(manager), 1, 20, hr).items().getFirst().action())
                .isEqualTo("space_visibility_changed");

        spaces.changeVisibility(auth(superAdmin), hr, false);
        assertThat(joinRequests.findCompanySpaces(auth(outsider)).items())
                .extracting(CompanySpaceResponse::name).containsExactly("영업", "인사");
    }

    @Test
    @DisplayName("숨기기는 그 공간의 관리자와 최고관리자만 하고, 구성원이나 다른 사람은 하지 못한다")
    void onlyManagersHideSpaces() {
        assertError(ErrorCode.FORBIDDEN, () -> spaces.changeVisibility(auth(member), sales, true));
        assertError(ErrorCode.SPACE_NOT_FOUND, () -> spaces.changeVisibility(auth(outsider), sales, true));
        assertError(ErrorCode.SPACE_PROTECTED, () -> spaces.changeVisibility(auth(superAdmin), "ALL", true));
        assertThat(spaces.changeVisibility(auth(superAdmin), sales, true).hidden()).isTrue();
    }

    @Test
    @DisplayName("들어가기를 요청하면 이유와 함께 기다리고, 같은 공간에 다시 요청하거나 이미 들어간 공간에 요청할 수 없다")
    void requestWaitsOnce() {
        SpaceJoinRequestResponse created = joinRequests.request(auth(outsider), sales, "  영업 자료를 보고 싶습니다. ");

        assertThat(created.status()).isEqualTo("pending");
        assertThat(created.reason()).isEqualTo("영업 자료를 보고 싶습니다.");
        assertThat(joinRequests.findCompanySpaces(auth(outsider)).items().getFirst())
                .extracting(CompanySpaceResponse::myStatus, CompanySpaceResponse::canRequest)
                .containsExactly("pending", false);
        assertError(ErrorCode.SPACE_JOIN_ALREADY_REQUESTED, () -> joinRequests.request(auth(outsider), sales, null));
        assertError(ErrorCode.SPACE_ALREADY_JOINED, () -> joinRequests.request(auth(member), sales, null));
        assertError(ErrorCode.SPACE_PROTECTED, () -> joinRequests.request(auth(outsider), "ALL", null));
        assertError(ErrorCode.SPACE_NOT_FOUND, () -> joinRequests.request(auth(outsider), "S없는공간", null));
        assertError(ErrorCode.INVALID_REQUEST, () -> joinRequests.request(auth(outsider), hr, "가".repeat(201)));
        assertThat(joinRequests.request(auth(outsider), hr, "  ").reason()).isNull();
    }

    @Test
    @DisplayName("요청한 사람은 기다리는 요청을 취소할 수 있고, 남의 요청이나 이미 처리된 요청은 취소하지 못한다")
    void requesterCancels() {
        long id = requestId(joinRequests.request(auth(outsider), sales, null));

        assertError(ErrorCode.SPACE_JOIN_REQUEST_NOT_FOUND, () -> joinRequests.cancel(auth(member), id));
        joinRequests.cancel(auth(outsider), id);
        assertThat(requestRepository.findById(id)).isEmpty();
        assertError(ErrorCode.SPACE_JOIN_REQUEST_NOT_FOUND, () -> joinRequests.cancel(auth(outsider), id));

        long again = requestId(joinRequests.request(auth(outsider), sales, null));
        joinRequests.reject(auth(manager), again);
        assertError(ErrorCode.SPACE_JOIN_REQUEST_DECIDED, () -> joinRequests.cancel(auth(outsider), again));
    }

    @Test
    @DisplayName("기다리는 요청은 그 공간의 관리자와 최고관리자만 보고, 구성원은 보지 못하고 다른 사람에게는 공간을 알리지 않는다")
    void managersSeePendingRequests() {
        joinRequests.request(auth(outsider), sales, "견적서를 같이 봐야 합니다.");

        assertThat(joinRequests.findPending(auth(manager), sales).items())
                .extracting("name", "email", "reason")
                .containsExactly(tuple("박외부", "outsider@ajt.com", "견적서를 같이 봐야 합니다."));
        assertThat(joinRequests.findPending(auth(superAdmin), sales).items()).hasSize(1);
        assertError(ErrorCode.FORBIDDEN, () -> joinRequests.findPending(auth(member), sales));
        assertError(ErrorCode.SPACE_NOT_FOUND, () -> joinRequests.findPending(auth(outsider), sales));
        assertThat(joinRequests.findPending(auth(manager), hr).items()).isEmpty();
    }

    @Test
    @DisplayName("승인하면 구성원으로 넣을 때처럼 들어가고 요청을 승인한 것으로 기록이 남으며, 다시 눌러도 한 번만 들어간다")
    void approveAddsMember() {
        long id = requestId(joinRequests.request(auth(outsider), sales, "영업 자료를 봐야 합니다."));

        SpaceJoinRequestResponse approved = joinRequests.approve(auth(manager), id);
        SpaceJoinRequestResponse again = joinRequests.approve(auth(manager), id);

        assertThat(approved.status()).isEqualTo("approved");
        assertThat(again.status()).isEqualTo("approved");
        assertThat(roleOf(sales, outsider)).isEqualTo(SpaceRole.MEMBER);
        var logs = activityLogs.find(auth(manager), 1, 20, sales).items();
        assertThat(logs).filteredOn(log -> log.target().startsWith("박외부"))
                .extracting("action", "actorName", "detail")
                .containsExactly(tuple("space_join_approved", "김관리", "이유: 영업 자료를 봐야 합니다."));
        assertThat(joinRequests.findPending(auth(manager), sales).items()).isEmpty();
        assertError(ErrorCode.SPACE_JOIN_REQUEST_DECIDED, () -> joinRequests.reject(auth(manager), id));
    }

    @Test
    @DisplayName("승인과 거절은 그 공간의 관리자와 최고관리자만 한다")
    void onlyManagersDecide() {
        long id = requestId(joinRequests.request(auth(outsider), sales, null));

        assertError(ErrorCode.FORBIDDEN, () -> joinRequests.approve(auth(member), id));
        assertError(ErrorCode.FORBIDDEN, () -> joinRequests.reject(auth(member), id));
        Member stranger = person("stranger", "정모름");
        // 들어가 있지 않은 사람에게는 있는 요청도 없는 요청과 똑같이 답한다. 다르면 번호를 넣어 보며 요청이 있는지 알아낸다.
        assertError(ErrorCode.SPACE_JOIN_REQUEST_NOT_FOUND, () -> joinRequests.approve(auth(stranger), id));
        assertError(ErrorCode.SPACE_JOIN_REQUEST_NOT_FOUND, () -> joinRequests.reject(auth(stranger), id));
        assertError(ErrorCode.SPACE_JOIN_REQUEST_NOT_FOUND, () -> joinRequests.approve(auth(stranger), 999_999L));
        assertError(ErrorCode.SPACE_JOIN_REQUEST_NOT_FOUND, () -> joinRequests.approve(auth(manager), 999_999L));

        assertThat(joinRequests.approve(auth(superAdmin), id).status()).isEqualTo("approved");
    }

    @Test
    @DisplayName("그사이 관리자로 들어간 사람의 요청을 승인해도 역할을 구성원으로 내리지 않는다")
    void approvingExistingMemberKeepsRole() {
        long id = requestId(joinRequests.request(auth(outsider), sales, null));
        // 바로 넣으면 기다리던 요청은 들어간 것으로 끝난다.
        spaces.putMember(auth(superAdmin), sales, outsider.getId(), SpaceRole.MANAGER);
        assertThat(joinRequests.findPending(auth(manager), sales).items()).isEmpty();

        assertThat(joinRequests.approve(auth(manager), id).status()).isEqualTo("approved");
        assertThat(roleOf(sales, outsider)).isEqualTo(SpaceRole.MANAGER);
    }

    @Test
    @DisplayName("거절하면 요청한 사람의 알림에 뜨고, 공간 찾기를 열어 보면 지워지며, 다시 요청할 수 있다")
    void rejectionIsNoticed() {
        long id = requestId(joinRequests.request(auth(outsider), sales, null));
        assertThat(notices.find(auth(manager)).pendingJoinRequestCount()).isEqualTo(1);
        assertThat(notices.find(auth(superAdmin)).pendingJoinRequestCount()).isEqualTo(1);
        assertThat(notices.find(auth(member)).pendingJoinRequestCount()).isZero();

        SpaceJoinRequestResponse rejected = joinRequests.reject(auth(manager), id);

        assertThat(rejected.status()).isEqualTo("rejected");
        assertThat(activityLogs.find(auth(manager), 1, 20, sales).items())
                .filteredOn(log -> log.target().startsWith("박외부"))
                .extracting("action", "actorName", "detail")
                .containsExactly(tuple("space_join_rejected", "김관리", null));
        assertThat(rejected.decidedByName()).isEqualTo("김관리");
        assertThat(spaceMemberRepository.findByScopeKeyAndMemberId(sales, outsider.getId())).isEmpty();
        assertThat(notices.find(auth(manager)).pendingJoinRequestCount()).isZero();
        assertThat(notices.find(auth(outsider)).joinRequestResultCount()).isEqualTo(1);
        CompanySpaceResponse listed = joinRequests.findCompanySpaces(auth(outsider)).items().getFirst();
        assertThat(listed.myStatus()).isEqualTo("rejected");
        assertThat(listed.canRequest()).isTrue();
        assertThat(joinRequests.reject(auth(manager), id).status()).as("다시 눌러도 같다").isEqualTo("rejected");
        assertError(ErrorCode.SPACE_JOIN_REQUEST_DECIDED, () -> joinRequests.approve(auth(manager), id));

        notices.markJoinRequestResultsSeen(auth(outsider));
        assertThat(notices.find(auth(outsider)).joinRequestResultCount()).isZero();

        SpaceJoinRequestResponse again = joinRequests.request(auth(outsider), sales, "다시 부탁드립니다.");
        assertThat(again.status()).isEqualTo("pending");
        assertThat(again.decidedByName()).isNull();
        assertThat(notices.find(auth(manager)).pendingJoinRequestCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("승인도 요청한 사람에게 알린다")
    void approvalIsNoticed() {
        long id = requestId(joinRequests.request(auth(outsider), sales, null));
        joinRequests.approve(auth(manager), id);

        assertThat(notices.find(auth(outsider)).joinRequestResultCount()).isEqualTo(1);
        assertThat(joinRequests.findCompanySpaces(auth(outsider)).items().getFirst().myStatus()).isEqualTo("member");
    }

    @Test
    @DisplayName("공간을 지우면 그 공간에 온 요청도 지운다")
    void deletingSpaceRemovesRequests() {
        joinRequests.request(auth(outsider), sales, null);

        spaces.delete(auth(superAdmin), sales);

        assertThat(requestRepository.findAll()).isEmpty();
        assertThat(notices.find(auth(superAdmin)).pendingJoinRequestCount()).isZero();
    }

    @Test
    @DisplayName("계정을 비활성화하면 그 사람이 기다리던 요청을 지운다")
    void deactivationRemovesPendingRequests() {
        joinRequests.request(auth(outsider), sales, null);
        long rejected = requestId(joinRequests.request(auth(outsider), hr, null));
        joinRequests.reject(auth(manager), rejected);
        UserUpdateRequest deactivate = new UserUpdateRequest();
        deactivate.setAccountStatus("inactive");

        members.updateUser(auth(superAdmin), outsider.getId(), deactivate);

        assertThat(requestRepository.findAll()).extracting(request -> request.scopeKey())
                .as("결정된 요청은 남는다").containsExactly(hr);
        assertThat(notices.find(auth(manager)).pendingJoinRequestCount()).isZero();
    }

    @Test
    @DisplayName("공간 목록의 관리하는 공간에는 기다리는 요청 수가 나온다")
    void spaceListCountsPendingRequests() {
        joinRequests.request(auth(outsider), sales, null);

        assertThat(spaces.findSpaces(auth(manager)).items())
                .filteredOn(space -> space.scopeKey().equals(sales))
                .extracting(SpaceResponse::joinRequestCount).containsExactly(1L);
        assertThat(spaces.findSpaces(auth(member)).items())
                .filteredOn(space -> space.scopeKey().equals(sales))
                .extracting(SpaceResponse::joinRequestCount).as("구성원에게는 세지 않는다").containsExactly(0L);
    }

    private long requestId(SpaceJoinRequestResponse response) {
        return Long.parseLong(response.requestId());
    }

    private Member person(String id, String name) {
        return memberRepository.save(Member.approvedMember(company, id + "@ajt.com", name, "h", id));
    }

    private SpaceRole roleOf(String scopeKey, Member target) {
        return spaceMemberRepository.findByScopeKeyAndMemberId(scopeKey, target.getId()).orElseThrow().role();
    }

    private static AuthenticatedMember auth(Member target) {
        return new AuthenticatedMember(target.getId(), target.getEmail(), target.getRole());
    }

    private static void assertError(ErrorCode code, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                exception -> assertThat(exception.errorCode()).isEqualTo(code));
    }
}
