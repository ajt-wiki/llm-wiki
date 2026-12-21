package com.ajt.backend.domain.member;

import com.ajt.backend.domain.activity.ActivityAction;
import com.ajt.backend.domain.activity.ActivityLogService;
import com.ajt.backend.domain.department.Department;
import com.ajt.backend.domain.department.DepartmentRepository;
import com.ajt.backend.domain.inquiry.InquiryAssigneePolicy;
import com.ajt.backend.domain.member.dto.SignupApprovalResponse;
import com.ajt.backend.domain.member.dto.SignupRejectionResponse;
import com.ajt.backend.domain.member.dto.SignupRequestListResponse;
import com.ajt.backend.domain.member.dto.SignupRequestSummaryResponse;
import com.ajt.backend.domain.member.dto.UserListResponse;
import com.ajt.backend.domain.member.dto.UserResponse;
import com.ajt.backend.domain.member.dto.UserSummaryResponse;
import com.ajt.backend.domain.member.dto.UserUpdateRequest;
import com.ajt.backend.domain.space.SpaceAccess;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.domain.space.SpaceManagerGuard;
import com.ajt.backend.domain.space.SpaceService;
import com.ajt.backend.domain.space.dto.SpaceMembershipResponse;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import com.ajt.backend.global.error.SpaceNeedingManagerResponse;
import com.ajt.backend.global.time.CompanyTime;
import jakarta.persistence.criteria.Predicate;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MemberService {

    private static final int DEFAULT_PAGE = 1;
    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 100;

    // 수정(S15P11B106-72): 사번 UNIQUE 충돌 시 새 트랜잭션으로 재시도하기 위한 최대 시도 횟수.
    //   동시 승인 경쟁은 매우 드물어 소수의 재시도로 충분하다.
    private static final int MAX_EMPLOYEE_NO_ATTEMPTS = 5;

    private final MemberRepository memberRepository;
    private final DepartmentRepository departmentRepository;
    private final InquiryAssigneePolicy inquiryAssigneePolicy;
    private final SpaceAccessPolicy spaceAccessPolicy;
    private final SpaceService spaceService;
    private final SpaceManagerGuard managerGuard;
    private final ActivityLogService activityLog;
    private final Clock clock;
    // 수정(S15P11B106-72): 사번 재시도는 승인 1회(approveSignupOnce)를 트랜잭션 단위로 실행하는데, 같은 빈의
    //   @Transactional 메서드를 this로 호출하면 프록시를 거치지 않아 트랜잭션 경계가 적용되지 않는다. 프록시
    //   인스턴스를 ObjectProvider로 지연 조회해 self 호출에 사용한다(생성자 순환 주입 방지).
    private final ObjectProvider<MemberService> selfProvider;

    public MemberService(
            MemberRepository memberRepository,
            DepartmentRepository departmentRepository,
            InquiryAssigneePolicy inquiryAssigneePolicy,
            SpaceAccessPolicy spaceAccessPolicy,
            SpaceService spaceService,
            SpaceManagerGuard managerGuard,
            ActivityLogService activityLog,
            Clock clock,
            ObjectProvider<MemberService> selfProvider
    ) {
        this.memberRepository = memberRepository;
        this.departmentRepository = departmentRepository;
        this.inquiryAssigneePolicy = inquiryAssigneePolicy;
        this.spaceAccessPolicy = spaceAccessPolicy;
        this.spaceService = spaceService;
        this.managerGuard = managerGuard;
        this.activityLog = activityLog;
        this.clock = clock;
        this.selfProvider = selfProvider;
    }

    /**
     * MEM-00 내 정보 조회 요구사항입니다.
     * 토큰의 회원 ID로 현재 사용자 정보를 다시 DB에서 읽어 최신 상태를 반환합니다.
     */
    @Transactional(readOnly = true)
    public UserResponse findMe(AuthenticatedMember loginMember) {
        Member member = findMember(loginMember.memberId());
        return UserResponse.from(member, spaceService.membershipsOf(member.getId()));
    }

    /**
     * MEM-01 사용자 목록 조회입니다.
     * 최고관리자와, 공간에 사람을 넣어야 하는 공간 관리자가 씁니다. 누가 어느 공간에 있는지는 최고관리자에게만
     * 보여 준다.
     */
    @Transactional(readOnly = true)
    public UserListResponse findUsers(
            AuthenticatedMember loginMember,
            Integer page,
            Integer size,
            String status,
            String signupStatus,
            String role,
            String departmentId,
            String keyword,
            String sort
    ) {
        SpaceAccess access = access(loginMember);
        if (!access.managesAnySpace()) {
            throw new BusinessException(ErrorCode.ADMIN_PERMISSION_REQUIRED);
        }
        Pageable pageable = createPageable(page, size, sort);
        // 수정(S15P11B106-260): 부서별 필터(departmentId)를 지원한다. 잘못된 값은 여기서 먼저 400으로 거른다.
        Long departmentIdValue = departmentId == null || departmentId.isBlank()
                ? null
                : parseId(departmentId, "부서 ID는 숫자 문자열이어야 합니다.");
        Page<Member> members = memberRepository.findAll(
                userSpecification(status, signupStatus, role, departmentIdValue, keyword), pageable);
        Map<Long, List<SpaceMembershipResponse>> spaces = access.isSuperAdmin()
                ? spaceService.membershipsOf(members.map(Member::getId).getContent())
                : Map.of();
        Page<UserSummaryResponse> result = members.map(member ->
                UserSummaryResponse.from(member, spaces.getOrDefault(member.getId(), List.of())));
        return UserListResponse.from(result);
    }

    /**
     * MEM-01b 관리자 사용자 단건 조회 요구사항입니다(S15P11B106-78).
     * 관리자 상세/수정 화면에서 특정 사용자 한 명의 최신 정보를 반환합니다. 목록을 훑어 찾지 않아도 되도록,
     * userId로 직접 조회한다. 존재하지 않으면 404(MEMBER_NOT_FOUND).
     */
    @Transactional(readOnly = true)
    public UserResponse findUser(AuthenticatedMember loginMember, Long userId) {
        requireSuperAdmin(loginMember, "사용자 상세 조회는 최고관리자만 가능합니다.");
        Member member = findMember(userId);
        return UserResponse.from(member, spaceService.membershipsOf(member.getId()));
    }

    /**
     * MEM-02 관리자 사용자 수정 요구사항입니다.
     * 전달된 값만 수정하고, 전달되지 않은 값은 기존 정보를 그대로 둡니다.
     */
    @Transactional
    public UserResponse updateUser(AuthenticatedMember loginMember, Long userId, UserUpdateRequest request) {
        // 최고관리자들의 수정을 한 줄로 세운 뒤 내가 아직 최고관리자인지 본다. 잠그지 않으면 두 사람이 동시에
        // 서로를 해제해 최고관리자가 한 명도 남지 않을 수 있다.
        // 고칠 사람도 함께 잠근다. 문의를 맡기는 쪽은 담당자 행을 공유 잠금으로 읽으므로, 잠그지 않으면 비활성화와
        // 맡기기가 서로를 못 보고 지나쳐 답할 사람 없는 문의가 남는다. 공간 삭제처럼 번호순으로 한 번에 잠근다.
        List<Member> locked = loginMember == null ? List.of() : memberRepository.lockActiveSuperAdminsAnd(userId);
        if (loginMember == null || locked.stream()
                .noneMatch(admin -> admin.getId().equals(loginMember.memberId()) && admin.isSuperAdmin())) {
            throw new BusinessException(ErrorCode.ADMIN_PERMISSION_REQUIRED, "사용자 정보 수정은 최고관리자만 가능합니다.");
        }
        Member member = locked.stream()
                .filter(candidate -> candidate.getId().equals(userId))
                .findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.MEMBER_NOT_FOUND));

        // 수정(S15P11B106-71): 가드 1 — 가입 승인(APPROVED)된 사용자만 이 API로 수정할 수 있다(FR-USR-007:
        //   "관리자는 승인된 사용자 계정을 조회·수정"). PENDING/REJECTED 계정을 여기서 ACTIVE·ADMIN으로 바꾸면
        //   가입 승인 절차를 우회한 무효 데이터가 되므로, 승인·거부 전용 API로만 상태를 바꾸도록 409로 막는다.
        if (member.getSignupStatus() != SignupStatus.APPROVED) {
            throw new BusinessException(ErrorCode.USER_NOT_MODIFIABLE);
        }

        // 수정: PATCH 부분 수정 규칙(§4.2). 이 4개 필드는 모두 필수라 비울 수 없으므로,
        //       "명시적 null"(키가 전달됐는데 값이 null)이면 400으로 거절한다. 키 생략은 그대로 둔다.
        rejectExplicitNull(request.namePresent(), request.name(), "name");
        rejectExplicitNull(request.rolePresent(), request.role(), "role");
        rejectExplicitNull(request.departmentIdPresent(), request.departmentId(), "departmentId");
        rejectExplicitNull(request.accountStatusPresent(), request.accountStatus(), "accountStatus");

        Department department = findDepartmentOrNull(request.departmentId());
        Role role = parseRoleOrNull(request.role());
        AccountStatus accountStatus = parseAccountStatusOrNull(request.accountStatus());

        // 수정(S15P11B106-78): 가드 3 — 최고관리자가 자기 역할을 해제하거나 자기 계정을 비활성화(INACTIVE)하면
        //   본인이 관리자 권한을 잃어 관리자 화면에 못 들어가는 운영 사고가 나므로 409로 거절한다. 이름·부서 등
        //   권한과 무관한 필드의 본인 수정은 허용한다.
        rejectSelfPrivilegeRemoval(loginMember, member, role, accountStatus);
        // 바꾸기 전에 그 사람이 관리하는 공간을 잠그고 본다. 막힌 계정은 자료를 승인하지 못한다.
        List<SpaceNeedingManagerResponse> stranded = accountStatus == AccountStatus.INACTIVE
                ? managerGuard.strandedIfBlocked(member)
                : List.of();
        Role oldRole = member.getRole();
        AccountStatus oldStatus = member.getAccountStatus();

        try {
            member.updateByAdmin(department, request.name(), role, accountStatus);
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, exception.getMessage());
        }
        // 공간에서 뺄 때처럼 바꾼 상태를 먼저 써 두고 남은 문의를 본다. 검사가 DB 를 읽어도 바뀐 값을 본다.
        memberRepository.flush();
        inquiryAssigneePolicy.requireNoOrphanedInquiry(member);
        SpaceManagerGuard.requireNone(stranded);
        if (member.getRole() != oldRole) {
            activityLog.record(loginMember.memberId(), ActivityAction.USER_ROLE_CHANGED, null,
                    ActivityLogService.nameOf(member), member.getRole() == Role.SUPER_ADMIN ? "최고관리자로 지정" : "최고관리자 해제");
        }
        if (member.getAccountStatus() != oldStatus && member.getAccountStatus() == AccountStatus.INACTIVE) {
            // 막힌 사람은 들어와도 로그인하지 못한다. 관리자가 처리할 요청으로 남겨 두지 않는다. 사람 행을 잠근 뒤라
            // 같은 사람의 요청·승인과 겹치지 않는다.
            spaceService.dropPendingJoinRequestsOf(member.getId());
        }
        if (member.getAccountStatus() != oldStatus) {
            activityLog.record(loginMember.memberId(), ActivityAction.USER_STATUS_CHANGED, null,
                    ActivityLogService.nameOf(member), member.getAccountStatus() == AccountStatus.ACTIVE ? "활성화" : "비활성화");
        }
        return UserResponse.from(member, spaceService.membershipsOf(member.getId()));
    }

    /**
     * MEM-03 가입 신청 목록 조회 요구사항입니다.
     * 관리자는 pending/approved/rejected 상태별로 가입 신청을 확인할 수 있습니다.
     */
    @Transactional(readOnly = true)
    public SignupRequestListResponse findSignupRequests(
            AuthenticatedMember loginMember,
            Integer page,
            Integer size,
            String status,
            String keyword
    ) {
        requireSuperAdmin(loginMember);
        Pageable pageable = createPageable(page, size, "createdAt,desc");
        Specification<Member> specification = signupRequestSpecification(status, keyword);
        Page<SignupRequestSummaryResponse> result = memberRepository.findAll(specification, pageable)
                .map(SignupRequestSummaryResponse::from);
        return SignupRequestListResponse.from(result);
    }

    /**
     * MEM-04 가입 신청 승인 요구사항입니다.
     * pending 회원에게 중복되지 않는 사번을 발급하고 approved/active 상태로 바꿉니다.
     *
     * <p>수정(S15P11B106-72): 사번은 "비어 있는 번호 찾기 → 저장"(check-then-act)이라 동시 승인 시 서로 같은
     * 번호를 고를 수 있고, 그때 뒤늦게 저장하는 쪽이 employee_no UNIQUE 제약에 걸려 500으로 실패했다.
     * 승인 1회(approveSignupOnce)를 트랜잭션 단위로 실행하고, 사번 충돌(DataIntegrityViolationException)이 나면
     * 오염된 트랜잭션을 롤백한 뒤 다음 번호로 다시 발급해 재시도한다. 이 메서드 자체는 트랜잭션이 아니며 self
     * 프록시로 호출하므로, 운영에서는 시도마다 새 트랜잭션이 열린다(자세한 전파 설명은 approveSignupOnce 참고).
     * 권한 검사는 트랜잭션 밖에서 먼저 한다.
     *
     * @param scopeKeys 승인하면서 넣을 공간. 비우면 전체 공개 공간만 볼 수 있다
     */
    public SignupApprovalResponse approveSignupRequest(
            AuthenticatedMember loginMember, Long userId, List<String> scopeKeys
    ) {
        requireSuperAdmin(loginMember);
        MemberService self = selfProvider.getObject();
        for (int attempt = 1; attempt <= MAX_EMPLOYEE_NO_ATTEMPTS; attempt++) {
            try {
                return self.approveSignupOnce(loginMember.memberId(), userId, scopeKeys);
            } catch (DataIntegrityViolationException conflict) {
                // 사번 UNIQUE 충돌: 동시 승인으로 같은 번호가 먼저 저장된 경우. 실패한 시도의 트랜잭션은 롤백됐으니
                // 다음 시도에서 회원을 다시 읽어 새 번호(직전 저장분이 반영된 다음 값)로 재발급한다.
                if (attempt == MAX_EMPLOYEE_NO_ATTEMPTS) {
                    throw new BusinessException(
                            ErrorCode.RESOURCE_CONFLICT,
                            "사번 발급이 반복적으로 충돌했습니다. 잠시 후 다시 시도해주세요."
                    );
                }
            }
        }
        // 도달 불가(루프에서 반환하거나 마지막 시도에서 예외를 던진다).
        throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR);
    }

    /**
     * 수정(S15P11B106-72): 가입 승인 1회를 트랜잭션 단위로 수행한다. 사번을 발급·저장한 뒤 즉시 flush 하여
     * employee_no UNIQUE 위반을 이 메서드 안에서 확정적으로 드러낸다(상위 재시도 루프가 잡을 수 있도록).
     *
     * <p>전파는 기본값(REQUIRED)이다. 운영에서는 상위 approveSignupRequest가 트랜잭션 없이(컨트롤러 직접 호출,
     * open-in-view=false) self 프록시로 호출하므로 이 메서드가 매 시도마다 새 트랜잭션·새 영속성 컨텍스트를 열고,
     * 충돌 시 그 트랜잭션만 롤백돼 재시도가 깨끗한 상태에서 진행된다. REQUIRES_NEW를 쓰지 않는 이유는, 통합테스트의
     * @Transactional 롤백 트랜잭션에 합류해 아직 커밋되지 않은 대기 회원을 볼 수 있게 하기 위함이다(테스트에서는
     * 실제 동시성 충돌이 없으므로 합류로 충분하다).
     */
    @Transactional
    public SignupApprovalResponse approveSignupOnce(long approverId, Long userId, List<String> scopeKeys) {
        Member member = findSignupRequest(userId);
        try {
            member.approveSignup(generateEmployeeNo());
        } catch (IllegalStateException exception) {
            throw new BusinessException(
                    ErrorCode.INVALID_SIGNUP_STATUS,
                    "승인 대기 상태의 신청만 승인할 수 있습니다."
            );
        }
        memberRepository.flush();
        activityLog.record(approverId, ActivityAction.SIGNUP_APPROVED, null, ActivityLogService.nameOf(member), null);
        spaceService.joinAll(approverId, member, scopeKeys);
        return SignupApprovalResponse.from(member);
    }

    /**
     * MEM-05 가입 신청 거절 요구사항입니다.
     * pending 회원을 rejected/inactive 상태로 바꾸고 회원 기록은 보존합니다.
     */
    @Transactional
    public SignupRejectionResponse rejectSignupRequest(AuthenticatedMember loginMember, Long userId) {
        requireSuperAdmin(loginMember);
        Member member = findSignupRequest(userId);
        try {
            member.rejectSignup();
        } catch (IllegalStateException exception) {
            throw new BusinessException(
                    ErrorCode.INVALID_SIGNUP_STATUS,
                    "승인 대기 상태의 신청만 거절할 수 있습니다."
            );
        }
        activityLog.record(loginMember.memberId(), ActivityAction.SIGNUP_REJECTED, null,
                ActivityLogService.nameOf(member), null);
        return SignupRejectionResponse.from(member);
    }

    private Member findMember(Long memberId) {
        return memberRepository.findById(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.MEMBER_NOT_FOUND));
    }

    /** 한 사람이 승인하는 동안 다른 사람이 거절하면 먼저 처리한 쪽만 남도록 잠가서 읽습니다. */
    private Member findSignupRequest(Long memberId) {
        return memberRepository.findByIdForUpdate(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SIGNUP_REQUEST_NOT_FOUND));
    }

    private SpaceAccess access(AuthenticatedMember loginMember) {
        if (loginMember == null) {
            throw new BusinessException(ErrorCode.ADMIN_PERMISSION_REQUIRED);
        }
        return spaceAccessPolicy.resolve(loginMember.memberId());
    }

    private void requireSuperAdmin(AuthenticatedMember loginMember) {
        requireSuperAdmin(loginMember, "가입 신청 관리는 최고관리자만 사용할 수 있습니다.");
    }

    private void requireSuperAdmin(AuthenticatedMember loginMember, String message) {
        if (!access(loginMember).isSuperAdmin()) {
            throw new BusinessException(ErrorCode.ADMIN_PERMISSION_REQUIRED, message);
        }
    }

    // 수정: PATCH 필드가 전달됐는데(present) 값이 null이면, 비울 수 없는 필수 필드이므로 400으로 거절한다(§4.2).
    private void rejectExplicitNull(boolean present, Object value, String field) {
        if (present && value == null) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, field + " 필드는 null일 수 없습니다.");
        }
    }

    // 수정(S15P11B106-78): 수정 대상이 로그인한 관리자 본인이고, 이번 수정으로 자기 역할을 MEMBER로 바꾸거나 계정을
    //   INACTIVE로 바꾸려 하면 409로 거절한다. 본인이 관리자 권한을 스스로 잃어 관리자 기능에 접근하지 못하는 사고를
    //   막는다. 전달되지 않은 역할·계정 상태(null)나 다른 사용자 수정은 이 검사에 걸리지 않는다.
    private void rejectSelfPrivilegeRemoval(
            AuthenticatedMember loginMember, Member target, Role newRole, AccountStatus newAccountStatus) {
        boolean isSelf = loginMember != null && target.getId().equals(loginMember.memberId());
        if (!isSelf) {
            return;
        }
        boolean demotesSelf = newRole == Role.MEMBER;
        boolean deactivatesSelf = newAccountStatus == AccountStatus.INACTIVE;
        if (demotesSelf || deactivatesSelf) {
            throw new BusinessException(ErrorCode.SELF_PRIVILEGE_REMOVAL_FORBIDDEN);
        }
    }

    private Pageable createPageable(Integer page, Integer size, String sortValue) {
        int safePage = page == null ? DEFAULT_PAGE : page;
        int safeSize = size == null ? DEFAULT_SIZE : size;
        if (safePage < 1) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "page는 1 이상이어야 합니다.");
        }
        if (safeSize < 1 || safeSize > MAX_SIZE) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "size는 1 이상 100 이하여야 합니다.");
        }
        return PageRequest.of(safePage - 1, safeSize, parseSort(sortValue));
    }

    private Sort parseSort(String sortValue) {
        if (sortValue == null || sortValue.isBlank()) {
            return Sort.by(Sort.Direction.DESC, "createdAt");
        }
        String[] values = sortValue.split(",", -1);
        String property = values[0].trim();
        if (!List.of("createdAt", "updatedAt", "name", "email").contains(property)) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "허용되지 않은 정렬 기준입니다.");
        }
        Sort.Direction direction = Sort.Direction.DESC;
        if (values.length > 1 && !values[1].isBlank()) {
            try {
                direction = Sort.Direction.fromString(values[1]);
            } catch (IllegalArgumentException exception) {
                throw new BusinessException(ErrorCode.INVALID_REQUEST, "정렬 방향은 asc 또는 desc만 사용할 수 있습니다.");
            }
        }
        return Sort.by(direction, property);
    }

    private Specification<Member> userSpecification(
            String status,
            String signupStatus,
            String role,
            Long departmentId,
            String keyword
    ) {
        return (root, query, criteriaBuilder) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (status != null && !status.isBlank()) {
                predicates.add(criteriaBuilder.equal(root.get("accountStatus"), parseAccountStatus(status)));
            }
            if (signupStatus != null && !signupStatus.isBlank()) {
                predicates.add(criteriaBuilder.equal(root.get("signupStatus"), parseSignupStatus(signupStatus)));
            }
            if (role != null && !role.isBlank()) {
                predicates.add(criteriaBuilder.equal(root.get("role"), parseRole(role)));
            }
            // 수정(S15P11B106-260): 부서별 필터. Member.department는 NOT NULL이라 id 비교로 안전하다.
            if (departmentId != null) {
                predicates.add(criteriaBuilder.equal(root.get("department").get("id"), departmentId));
            }
            // 직원 현황 검색: 이름·이메일 + 소속 부서명(department.name)까지 OR 검색한다(S15P11B106-146).
            addKeywordPredicate(keyword, root, true, criteriaBuilder, predicates);
            return criteriaBuilder.and(predicates.toArray(Predicate[]::new));
        };
    }

    private Specification<Member> signupRequestSpecification(String status, String keyword) {
        return (root, query, criteriaBuilder) -> {
            List<Predicate> predicates = new ArrayList<>();
            SignupStatus targetStatus = status == null || status.isBlank()
                    ? SignupStatus.PENDING
                    : parseSignupStatus(status);
            predicates.add(criteriaBuilder.equal(root.get("signupStatus"), targetStatus));
            // 가입 신청 검색은 이번 범위가 아니므로 부서명 검색은 포함하지 않는다(이름·이메일만).
            addKeywordPredicate(keyword, root, false, criteriaBuilder, predicates);
            return criteriaBuilder.and(predicates.toArray(Predicate[]::new));
        };
    }

    private void addKeywordPredicate(
            String keyword,
            jakarta.persistence.criteria.Root<Member> root,
            boolean includeDepartmentName,
            jakarta.persistence.criteria.CriteriaBuilder criteriaBuilder,
            List<Predicate> predicates
    ) {
        if (keyword == null || keyword.isBlank()) {
            return;
        }
        String likeKeyword = "%" + keyword.trim().toLowerCase(Locale.ROOT) + "%";
        List<Predicate> keywordConditions = new ArrayList<>();
        keywordConditions.add(criteriaBuilder.like(criteriaBuilder.lower(root.get("name")), likeKeyword));
        keywordConditions.add(criteriaBuilder.like(criteriaBuilder.lower(root.get("email")), likeKeyword));
        // 수정(S15P11B106-146): 직원 현황 검색은 소속 부서명(department.name)도 OR 조건으로 포함한다.
        //   Member.department는 NOT NULL이라 inner join으로 안전하다(행 손실·중복 없음). keyword가 있을 때만 조인한다.
        if (includeDepartmentName) {
            keywordConditions.add(criteriaBuilder.like(
                    criteriaBuilder.lower(root.join("department").get("name")), likeKeyword));
        }
        predicates.add(criteriaBuilder.or(keywordConditions.toArray(Predicate[]::new)));
    }

    private Department findDepartmentOrNull(String departmentId) {
        if (departmentId == null || departmentId.isBlank()) {
            return null;
        }
        Long id = parseId(departmentId, "부서 ID는 숫자 문자열이어야 합니다.");
        return departmentRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.DEPARTMENT_NOT_FOUND));
    }

    private Role parseRoleOrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return parseRole(value);
    }

    private AccountStatus parseAccountStatusOrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return parseAccountStatus(value);
    }

    private Role parseRole(String value) {
        try {
            return Role.fromApiValue(value);
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, exception.getMessage());
        }
    }

    private SignupStatus parseSignupStatus(String value) {
        try {
            return SignupStatus.fromApiValue(value);
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, exception.getMessage());
        }
    }

    private AccountStatus parseAccountStatus(String value) {
        try {
            return AccountStatus.fromApiValue(value);
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, exception.getMessage());
        }
    }

    private Long parseId(String value, String errorMessage) {
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException exception) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, errorMessage);
        }
    }

    private String generateEmployeeNo() {
        // 연도는 회사 시간으로 센다. UTC 로 세면 새해 아침 9시 전에 승인한 사람이 지난해 사번을 받는다.
        String prefix = "AJT-%d-".formatted(clock.instant().atZone(CompanyTime.zone()).getYear());
        int sequence = 1;
        String employeeNo;
        do {
            employeeNo = prefix + "%04d".formatted(sequence++);
        } while (memberRepository.existsByEmployeeNo(employeeNo));
        return employeeNo;
    }
}
