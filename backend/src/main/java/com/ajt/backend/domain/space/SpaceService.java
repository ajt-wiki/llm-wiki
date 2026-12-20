package com.ajt.backend.domain.space;

import com.ajt.backend.domain.activity.ActivityAction;
import com.ajt.backend.domain.activity.ActivityLogService;
import com.ajt.backend.domain.document.DefaultDocumentCategoryEnsurer;
import com.ajt.backend.domain.document.model.AiJobStatus;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.AiJobRepository;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.document.service.SpaceContentEraser;
import com.ajt.backend.domain.inquiry.InquiryAssigneePolicy;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.schedule.service.ScheduleService;
import com.ajt.backend.domain.space.dto.SpaceListResponse;
import com.ajt.backend.domain.space.dto.SpaceMemberListResponse;
import com.ajt.backend.domain.space.dto.SpaceMemberResponse;
import com.ajt.backend.domain.space.dto.SpaceMembershipResponse;
import com.ajt.backend.domain.space.dto.SpaceResponse;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 공간을 만들고 사람을 넣고 뺍니다.
 *
 * <p>최고관리자는 공간을 만들고 지우고 공간 관리자를 정한다. 공간 관리자는 구성원을 넣고 뺀다. 최고관리자도
 * 들어가지 않은 공간의 자료는 보지 못하고, 봐야 하면 스스로 들어간다.
 */
@Service
@Transactional(readOnly = true)
public class SpaceService {

    private static final Comparator<WikiScope> ALL_FIRST =
            Comparator.comparing((WikiScope space) -> !space.isAll()).thenComparing(WikiScope::name);

    private final WikiScopeRepository spaceRepository;
    private final SpaceMemberRepository spaceMemberRepository;
    private final MemberRepository memberRepository;
    private final ScheduleService scheduleService;
    private final AiJobRepository aiJobRepository;
    private final SpaceAccessPolicy spaceAccessPolicy;
    private final SpaceDeletionLock deletionLock;
    private final SpaceContentEraser contentEraser;
    private final DefaultDocumentCategoryEnsurer categoryEnsurer;
    private final InquiryAssigneePolicy inquiryAssigneePolicy;
    private final ActivityLogService activityLog;

    public SpaceService(
            WikiScopeRepository spaceRepository,
            SpaceMemberRepository spaceMemberRepository,
            MemberRepository memberRepository,
            ScheduleService scheduleService,
            AiJobRepository aiJobRepository,
            SpaceAccessPolicy spaceAccessPolicy,
            SpaceDeletionLock deletionLock,
            SpaceContentEraser contentEraser,
            DefaultDocumentCategoryEnsurer categoryEnsurer,
            InquiryAssigneePolicy inquiryAssigneePolicy,
            ActivityLogService activityLog
    ) {
        this.spaceRepository = spaceRepository;
        this.spaceMemberRepository = spaceMemberRepository;
        this.memberRepository = memberRepository;
        this.scheduleService = scheduleService;
        this.aiJobRepository = aiJobRepository;
        this.spaceAccessPolicy = spaceAccessPolicy;
        this.deletionLock = deletionLock;
        this.contentEraser = contentEraser;
        this.categoryEnsurer = categoryEnsurer;
        this.inquiryAssigneePolicy = inquiryAssigneePolicy;
        this.activityLog = activityLog;
    }

    /** 들어가 있는 공간을 보여 줍니다. 최고관리자에게는 들어가지 않은 공간도 이름과 인원까지 보여 준다. */
    public SpaceListResponse findSpaces(AuthenticatedMember loginMember) {
        SpaceAccess access = access(loginMember);
        List<WikiScope> spaces = access.isSuperAdmin()
                ? spaceRepository.findAll()
                : spaceRepository.findAllById(access.readableScopeKeys());
        List<SpaceMember> all = spaceMemberRepository
                .findAllByScopeKeyIn(spaces.stream().map(WikiScope::scopeKey).toList());
        Map<String, List<SpaceMember>> members = all.stream().collect(Collectors.groupingBy(SpaceMember::scopeKey));
        Set<Long> activeIds = activeIds(all);
        return new SpaceListResponse(spaces.stream()
                .sorted(ALL_FIRST)
                .map(space -> toResponse(space, access, members.getOrDefault(space.scopeKey(), List.of()), activeIds))
                .toList());
    }

    /** 만든 사람이 첫 관리자가 됩니다. 관리자가 없으면 올린 자료를 아무도 처리하지 못한다. */
    @Transactional
    public SpaceResponse create(AuthenticatedMember loginMember, String name) {
        requireSuperAdmin(loginMember);
        WikiScope space = named(() -> WikiScope.create(name));
        if (spaceRepository.existsByName(space.name())) {
            throw new BusinessException(ErrorCode.SPACE_NAME_DUPLICATED);
        }
        rejectingRace(ErrorCode.SPACE_NAME_DUPLICATED, () -> spaceRepository.saveAndFlush(space));
        SpaceMember creator = spaceMemberRepository.save(
                SpaceMember.of(space.scopeKey(), loginMember.memberId(), SpaceRole.MANAGER));
        categoryEnsurer.ensureFor(space);
        activityLog.record(loginMember.memberId(), ActivityAction.SPACE_CREATED, space.scopeKey(), space.name(), null);
        return toResponse(space, access(loginMember), List.of(creator));
    }

    @Transactional
    public SpaceResponse rename(AuthenticatedMember loginMember, String scopeKey, String name) {
        requireSuperAdmin(loginMember);
        WikiScope space = findChangeable(scopeKey);
        String oldName = space.name();
        named(() -> {
            space.rename(name);
            return space;
        });
        rejectingRace(ErrorCode.SPACE_NAME_DUPLICATED, () -> spaceRepository.saveAndFlush(space));
        activityLog.record(loginMember.memberId(), ActivityAction.SPACE_RENAMED, scopeKey,
                space.name(), "바꾸기 전: " + oldName);
        return toResponse(space, access(loginMember), spaceMemberRepository.findAllByScopeKey(scopeKey));
    }

    /** 공간에 든 문서와 위키까지 지웁니다. 되돌릴 수 없다. */
    @Transactional
    public void delete(AuthenticatedMember loginMember, String scopeKey) {
        requireSuperAdmin(loginMember);
        WikiScope space = findChangeable(scopeKey);
        if (!deletionLock.acquire(scopeKey)) {
            throw new BusinessException(ErrorCode.SPACE_NOT_FOUND);
        }
        if (aiJobRepository.existsByScopeKeyAndStatusIn(
                scopeKey, List.of(AiJobStatus.WAITING, AiJobStatus.PROCESSING))) {
            throw new BusinessException(ErrorCode.WIKI_EDIT_IN_PROGRESS);
        }
        List<Long> managers = spaceMemberRepository.findAllByScopeKey(scopeKey).stream()
                .filter(SpaceMember::isManager)
                .map(SpaceMember::memberId)
                .sorted()
                .toList();
        activityLog.record(loginMember.memberId(), ActivityAction.SPACE_DELETED, scopeKey, space.name(), null);
        scheduleService.removeSpace(scopeKey);
        spaceMemberRepository.deleteAllInScope(scopeKey);
        contentEraser.eraseAll(space);
        spaceRepository.delete(space);
        spaceRepository.flush();
        inquiryAssigneePolicy.requireNoOrphanedInquiry(managers.stream()
                .map(memberRepository::findByIdForUpdate)
                .flatMap(Optional::stream)
                .toList());
    }

    public SpaceMemberListResponse findMembers(AuthenticatedMember loginMember, String scopeKey) {
        SpaceAccess access = access(loginMember);
        WikiScope space = findChangeable(scopeKey);
        requireVisible(access, space.scopeKey());
        List<SpaceMember> spaceMembers = spaceMemberRepository.findAllByScopeKey(scopeKey);
        Map<Long, Member> members = memberRepository
                .findAllById(spaceMembers.stream().map(SpaceMember::memberId).toList()).stream()
                .collect(Collectors.toMap(Member::getId, Function.identity()));
        return new SpaceMemberListResponse(spaceMembers.stream()
                .sorted(Comparator.comparing(SpaceMember::role)
                        .thenComparing(spaceMember -> members.get(spaceMember.memberId()).getName()))
                .map(spaceMember -> SpaceMemberResponse.of(spaceMember, members.get(spaceMember.memberId())))
                .toList());
    }

    /** 사람을 넣거나 역할을 바꿉니다. 관리자를 정하고 내리는 것은 최고관리자만 합니다. */
    @Transactional
    public SpaceMemberResponse putMember(
            AuthenticatedMember loginMember, String scopeKey, long memberId, SpaceRole role
    ) {
        SpaceAccess access = access(loginMember);
        findChangeable(scopeKey);
        requireVisible(access, scopeKey);
        Member member = memberRepository.findByIdForUpdate(memberId)
                .filter(Member::isLoginAllowed)
                .orElseThrow(() -> new BusinessException(ErrorCode.SPACE_MEMBER_NOT_ELIGIBLE));
        SpaceMember existing = spaceMemberRepository.findByScopeKeyAndMemberId(scopeKey, memberId).orElse(null);
        boolean touchesManager = role == SpaceRole.MANAGER || (existing != null && existing.isManager());
        if (!access.isSuperAdmin() && (touchesManager || !access.canManage(scopeKey))) {
            throw new BusinessException(ErrorCode.FORBIDDEN, touchesManager
                    ? "공간 관리자는 최고관리자만 정할 수 있습니다."
                    : "공간 관리자만 사람을 넣을 수 있습니다.");
        }
        SpaceMember saved;
        if (existing == null) {
            // 같은 사람을 겹쳐 넣는 일은 위의 잠금이 막는다. 여기서 걸리면 그사이 공간이 지워진 것이다.
            saved = rejectingRace(ErrorCode.SPACE_NOT_FOUND, () ->
                    spaceMemberRepository.saveAndFlush(SpaceMember.of(scopeKey, memberId, role)));
        } else {
            existing.changeRole(role);
            saved = spaceMemberRepository.saveAndFlush(existing);
            inquiryAssigneePolicy.requireNoOrphanedInquiry(member);
        }
        recordJoin(loginMember.memberId(), scopeKey, member, existing == null, role);
        return SpaceMemberResponse.of(saved, member);
    }

    private void recordJoin(long actorId, String scopeKey, Member member, boolean joined, SpaceRole role) {
        ActivityAction action = !joined ? ActivityAction.SPACE_MEMBER_ROLE_CHANGED
                : actorId == member.getId() ? ActivityAction.SPACE_ENTERED : ActivityAction.SPACE_MEMBER_ADDED;
        activityLog.record(actorId, action, scopeKey, ActivityLogService.nameOf(member),
                role == SpaceRole.MANAGER ? "공간 관리자" : "구성원");
    }

    /** 사람을 뺍니다. 스스로 나가는 것은 누구나 할 수 있습니다. */
    @Transactional
    public void removeMember(AuthenticatedMember loginMember, String scopeKey, long memberId) {
        SpaceAccess access = access(loginMember);
        findChangeable(scopeKey);
        requireVisible(access, scopeKey);
        Member member = memberRepository.findByIdForUpdate(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SPACE_MEMBER_NOT_FOUND));
        SpaceMember spaceMember = spaceMemberRepository.findByScopeKeyAndMemberId(scopeKey, memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SPACE_MEMBER_NOT_FOUND));
        boolean self = loginMember.memberId() == memberId;
        boolean allowed = self || access.isSuperAdmin()
                || (access.canManage(scopeKey) && !spaceMember.isManager());
        if (!allowed) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        spaceMemberRepository.delete(spaceMember);
        spaceMemberRepository.flush();
        inquiryAssigneePolicy.requireNoOrphanedInquiry(member);
        activityLog.record(loginMember.memberId(), ActivityAction.SPACE_MEMBER_REMOVED, scopeKey,
                ActivityLogService.nameOf(member), self ? "스스로 나감" : null);
    }

    /** 가입을 승인하면서 공간에 넣습니다. 승인한 사람이 최고관리자인지는 부르는 쪽에서 확인합니다. */
    @Transactional
    public void joinAll(long approverId, Member member, Collection<String> scopeKeys) {
        for (String scopeKey : scopeKeys.stream().distinct().sorted().toList()) {
            findChangeable(scopeKey);
            spaceMemberRepository.save(SpaceMember.of(scopeKey, member.getId(), SpaceRole.MEMBER));
            recordJoin(approverId, scopeKey, member, true, SpaceRole.MEMBER);
        }
    }

    public List<SpaceMembershipResponse> membershipsOf(long memberId) {
        return membershipsOf(List.of(memberId)).getOrDefault(memberId, List.of());
    }

    public Map<Long, List<SpaceMembershipResponse>> membershipsOf(Collection<Long> memberIds) {
        List<SpaceMember> spaceMembers = spaceMemberRepository.findAllByMemberIdIn(memberIds);
        Map<String, WikiScope> spaces = spaceRepository
                .findAllById(spaceMembers.stream().map(SpaceMember::scopeKey).distinct().toList()).stream()
                .collect(Collectors.toMap(WikiScope::scopeKey, Function.identity()));
        return spaceMembers.stream()
                .sorted(Comparator.comparing(spaceMember -> spaces.get(spaceMember.scopeKey()).name()))
                .collect(Collectors.groupingBy(SpaceMember::memberId, Collectors.mapping(
                        spaceMember -> SpaceMembershipResponse.of(spaceMember, spaces.get(spaceMember.scopeKey())),
                        Collectors.toList())));
    }

    private SpaceResponse toResponse(WikiScope space, SpaceAccess access, List<SpaceMember> members) {
        return toResponse(space, access, members, activeIds(members));
    }

    /**
     * 관리자 수는 로그인할 수 있는 관리자만 센다. 막힌 계정을 세면 올라온 자료를 승인할 사람이 없는데도
     * 「관리자가 없습니다」 안내가 뜨지 않는다.
     */
    private SpaceResponse toResponse(WikiScope space, SpaceAccess access, List<SpaceMember> members, Set<Long> activeIds) {
        return new SpaceResponse(
                space.scopeKey(),
                space.name(),
                access.roleIn(space.scopeKey()).map(SpaceRole::apiValue).orElse(null),
                access.canManage(space.scopeKey()),
                members.size(),
                members.stream()
                        .filter(SpaceMember::isManager)
                        .filter(spaceMember -> activeIds.contains(spaceMember.memberId()))
                        .count());
    }

    /** 로그인할 수 있는(가입 승인 + 활성) 사람의 ID. */
    private Set<Long> activeIds(Collection<SpaceMember> members) {
        return memberRepository.findAllById(members.stream().map(SpaceMember::memberId).distinct().toList()).stream()
                .filter(Member::isLoginAllowed)
                .map(Member::getId)
                .collect(Collectors.toSet());
    }

    private SpaceAccess access(AuthenticatedMember loginMember) {
        if (loginMember == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        return spaceAccessPolicy.resolve(loginMember.memberId());
    }

    private void requireSuperAdmin(AuthenticatedMember loginMember) {
        if (!access(loginMember).isSuperAdmin()) {
            throw new BusinessException(ErrorCode.ADMIN_PERMISSION_REQUIRED, "공간은 최고관리자만 만들고 바꿀 수 있습니다.");
        }
    }

    private void requireVisible(SpaceAccess access, String scopeKey) {
        if (!access.isSuperAdmin() && !access.canRead(scopeKey)) {
            throw new BusinessException(ErrorCode.SPACE_NOT_FOUND);
        }
    }

    private WikiScope findChangeable(String scopeKey) {
        WikiScope space = spaceRepository.findById(scopeKey)
                .orElseThrow(() -> new BusinessException(ErrorCode.SPACE_NOT_FOUND));
        if (space.isAll()) {
            throw new BusinessException(ErrorCode.SPACE_PROTECTED);
        }
        return space;
    }

    private static <T> T named(Supplier<T> change) {
        try {
            return change.get();
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, exception.getMessage());
        }
    }

    /** 먼저 확인했어도 동시에 들어온 요청이 앞설 수 있습니다. 그때는 DB 의 유니크 제약이 막는다. */
    private static <T> T rejectingRace(ErrorCode code, Supplier<T> save) {
        try {
            return save.get();
        } catch (DataIntegrityViolationException exception) {
            throw new BusinessException(code);
        }
    }
}
