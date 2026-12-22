package com.ajt.backend.domain.space;

import com.ajt.backend.domain.activity.ActivityAction;
import com.ajt.backend.domain.activity.ActivityLogService;
import com.ajt.backend.domain.document.model.WikiScope;
import com.ajt.backend.domain.document.repository.WikiScopeRepository;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.space.dto.CompanySpaceListResponse;
import com.ajt.backend.domain.space.dto.CompanySpaceResponse;
import com.ajt.backend.domain.space.dto.PendingJoinRequestListResponse;
import com.ajt.backend.domain.space.dto.PendingJoinRequestResponse;
import com.ajt.backend.domain.space.dto.SpaceJoinRequestResponse;
import com.ajt.backend.domain.space.dto.SpaceManagerResponse;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 공간 찾기와 들어가기 요청입니다.
 *
 * <p>직원은 다른 직원에게 숨기지 않은 공간의 이름·관리자·인원만 보고 들어가기를 요청한다. 그 공간의 관리자나
 * 최고관리자가 승인하면 구성원으로 넣을 때와 같은 길({@link SpaceService#putMember})로 들어간다.
 *
 * <p>잠금 순서는 사람 → 요청 → 공간이다. 요청한 사람의 행을 먼저 잠가 같은 사람의 요청·취소·승인·비활성화가
 * 한 줄로 서고, 공간 삭제는 요청을 공간보다 먼저 잠근다({@link SpaceDeletionLock}).
 */
@Service
@Transactional(readOnly = true)
public class SpaceJoinRequestService {

    private final SpaceJoinRequestRepository requestRepository;
    private final SpaceMemberRepository spaceMemberRepository;
    private final WikiScopeRepository spaceRepository;
    private final MemberRepository memberRepository;
    private final SpaceAccessPolicy spaceAccessPolicy;
    private final SpaceService spaceService;
    private final ActivityLogService activityLog;

    public SpaceJoinRequestService(
            SpaceJoinRequestRepository requestRepository,
            SpaceMemberRepository spaceMemberRepository,
            WikiScopeRepository spaceRepository,
            MemberRepository memberRepository,
            SpaceAccessPolicy spaceAccessPolicy,
            SpaceService spaceService,
            ActivityLogService activityLog
    ) {
        this.requestRepository = requestRepository;
        this.spaceMemberRepository = spaceMemberRepository;
        this.spaceRepository = spaceRepository;
        this.memberRepository = memberRepository;
        this.spaceAccessPolicy = spaceAccessPolicy;
        this.spaceService = spaceService;
        this.activityLog = activityLog;
    }

    /**
     * 회사의 공간을 보여 줍니다. 숨긴 공간은 들어가 있거나, 기다리는 요청이나 아직 보지 않은 결과가 있을 때만 보인다.
     * 전체 공개 공간은 누구나 이미 보고 있어 싣지 않는다.
     */
    public CompanySpaceListResponse findCompanySpaces(AuthenticatedMember loginMember) {
        long me = requireLogin(loginMember);
        Set<String> joined = spaceMemberRepository.findAllByMemberId(me).stream()
                .map(SpaceMember::scopeKey).collect(Collectors.toSet());
        Map<String, SpaceJoinRequest> mine = requestRepository.findAllByMemberId(me).stream()
                .collect(Collectors.toMap(SpaceJoinRequest::scopeKey, Function.identity()));
        List<WikiScope> spaces = spaceRepository.findAll().stream()
                .filter(space -> !space.isAll())
                .filter(space -> !space.isHidden() || joined.contains(space.scopeKey())
                        || stillToShow(mine.get(space.scopeKey())))
                .sorted(Comparator.comparing(WikiScope::name))
                .toList();
        Map<String, List<SpaceMember>> members = spaceMemberRepository
                .findAllByScopeKeyIn(spaces.stream().map(WikiScope::scopeKey).toList()).stream()
                .collect(Collectors.groupingBy(SpaceMember::scopeKey));
        Map<Long, Member> people = memberRepository.findAllById(members.values().stream()
                        .flatMap(List::stream)
                        .filter(SpaceMember::isManager)
                        .map(SpaceMember::memberId)
                        .collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(Member::getId, Function.identity()));
        Map<Long, String> deciders = namesOf(mine.values().stream()
                .map(SpaceJoinRequest::decidedBy).filter(Objects::nonNull).collect(Collectors.toSet()));
        return new CompanySpaceListResponse(spaces.stream().map(space -> {
            List<SpaceMember> inSpace = members.getOrDefault(space.scopeKey(), List.of());
            SpaceJoinRequest request = mine.get(space.scopeKey());
            String status = statusOf(joined.contains(space.scopeKey()), request);
            boolean canRequest = !space.isHidden() && (status.equals("none") || status.equals("rejected"));
            return new CompanySpaceResponse(
                    space.scopeKey(),
                    space.name(),
                    managersOf(inSpace, people),
                    inSpace.size(),
                    status,
                    request == null ? null : SpaceJoinRequestResponse.of(request, deciders.get(request.decidedBy())),
                    canRequest);
        }).toList());
    }

    /** 들어가기를 요청합니다. 거절된 뒤에는 다시 요청할 수 있다. */
    @Transactional
    public SpaceJoinRequestResponse request(AuthenticatedMember loginMember, String scopeKey, String reason) {
        long me = requireLogin(loginMember);
        memberRepository.findByIdForUpdate(me)
                .filter(Member::isLoginAllowed)
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
        WikiScope space = spaceRepository.findById(scopeKey)
                .orElseThrow(() -> new BusinessException(ErrorCode.SPACE_NOT_FOUND));
        if (space.isAll()) {
            throw new BusinessException(ErrorCode.SPACE_PROTECTED);
        }
        if (spaceMemberRepository.findByScopeKeyAndMemberId(scopeKey, me).isPresent()) {
            throw new BusinessException(ErrorCode.SPACE_ALREADY_JOINED);
        }
        // 숨긴 공간은 없는 공간과 똑같이 답한다. 있다는 것도 알리지 않는다.
        if (space.isHidden()) {
            throw new BusinessException(ErrorCode.SPACE_NOT_FOUND);
        }
        // 다시 요청할 줄도 잠근다. 그사이 공간을 지우고 있으면 기다렸다가 없는 것으로 본다.
        SpaceJoinRequest existing = requestRepository.findByScopeKeyAndMemberIdForUpdate(scopeKey, me).orElse(null);
        if (existing != null && existing.isPending()) {
            throw new BusinessException(ErrorCode.SPACE_JOIN_ALREADY_REQUESTED);
        }
        SpaceJoinRequest request;
        try {
            if (existing == null) {
                request = SpaceJoinRequest.create(scopeKey, me, reason);
            } else {
                existing.reopen(reason);
                request = existing;
            }
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, exception.getMessage());
        }
        try {
            // 같은 사람의 요청은 위의 잠금이 한 줄로 세운다. 여기서 걸리면 그사이 공간이 지워진 것이다.
            return SpaceJoinRequestResponse.of(requestRepository.saveAndFlush(request), null);
        } catch (DataIntegrityViolationException exception) {
            throw new BusinessException(ErrorCode.SPACE_NOT_FOUND);
        }
    }

    /** 요청한 사람이 기다리는 요청을 거둡니다. 결정된 요청은 거두지 못한다. */
    @Transactional
    public void cancel(AuthenticatedMember loginMember, long requestId) {
        long me = requireLogin(loginMember);
        memberRepository.findByIdForUpdate(me);
        SpaceJoinRequest request = requestRepository.findByIdForUpdate(requestId)
                .filter(found -> found.memberId() == me)
                .orElseThrow(() -> new BusinessException(ErrorCode.SPACE_JOIN_REQUEST_NOT_FOUND));
        if (!request.isPending()) {
            throw new BusinessException(ErrorCode.SPACE_JOIN_REQUEST_DECIDED, decidedMessage(request));
        }
        requestRepository.delete(request);
    }

    /** 이 공간에 온, 기다리는 요청입니다. 그 공간의 관리자와 최고관리자가 본다. */
    public PendingJoinRequestListResponse findPending(AuthenticatedMember loginMember, String scopeKey) {
        SpaceAccess access = access(loginMember);
        WikiScope space = spaceRepository.findById(scopeKey)
                .orElseThrow(() -> new BusinessException(ErrorCode.SPACE_NOT_FOUND));
        if (space.isAll()) {
            throw new BusinessException(ErrorCode.SPACE_PROTECTED);
        }
        requireDecider(access, scopeKey);
        List<SpaceJoinRequest> requests = requestRepository
                .findAllByScopeKeyAndStatusOrderByCreatedAtAsc(scopeKey, SpaceJoinRequestStatus.PENDING);
        Map<Long, Member> people = memberRepository
                .findAllById(requests.stream().map(SpaceJoinRequest::memberId).toList()).stream()
                .collect(Collectors.toMap(Member::getId, Function.identity()));
        return new PendingJoinRequestListResponse(requests.stream()
                .map(request -> PendingJoinRequestResponse.of(request, people.get(request.memberId())))
                .toList());
    }

    /**
     * 승인하면 구성원으로 넣습니다. 이미 승인한 요청을 다시 승인해도 결과가 같고, 그사이 들어간 사람의 역할은 건드리지
     * 않는다.
     */
    @Transactional
    public SpaceJoinRequestResponse approve(AuthenticatedMember loginMember, long requestId) {
        SpaceJoinRequest request = lockForDecision(loginMember, requestId);
        if (request.status() == SpaceJoinRequestStatus.REJECTED) {
            throw new BusinessException(ErrorCode.SPACE_JOIN_REQUEST_DECIDED, decidedMessage(request));
        }
        if (request.isPending()) {
            request.approve(loginMember.memberId(), Instant.now());
            requestRepository.flush();
            if (spaceMemberRepository.findByScopeKeyAndMemberId(request.scopeKey(), request.memberId()).isEmpty()) {
                spaceService.putMember(loginMember, request.scopeKey(), request.memberId(), SpaceRole.MEMBER, false);
            }
            recordDecision(loginMember, request, ActivityAction.SPACE_JOIN_APPROVED);
        }
        return response(request);
    }

    /** 거절합니다. 요청한 사람의 알림에 뜬다. 이미 거절한 요청을 다시 거절해도 결과가 같다. */
    @Transactional
    public SpaceJoinRequestResponse reject(AuthenticatedMember loginMember, long requestId) {
        SpaceJoinRequest request = lockForDecision(loginMember, requestId);
        if (request.status() == SpaceJoinRequestStatus.APPROVED) {
            throw new BusinessException(ErrorCode.SPACE_JOIN_REQUEST_DECIDED, decidedMessage(request));
        }
        if (request.isPending()) {
            request.reject(loginMember.memberId(), Instant.now());
            requestRepository.flush();
            recordDecision(loginMember, request, ActivityAction.SPACE_JOIN_REJECTED);
        }
        return response(request);
    }

    /** 요청을 승인·거절한 일을 남깁니다. 나중에 보는 관리자가 바로 넣은 것과 구별하고, 요청한 사람이 적은 이유도 본다. */
    private void recordDecision(AuthenticatedMember loginMember, SpaceJoinRequest request, ActivityAction action) {
        String reason = request.reason();
        activityLog.record(loginMember.memberId(), action, request.scopeKey(), activityLog.nameOf(request.memberId()),
                reason == null || reason.isBlank() ? null : "이유: " + reason.strip());
    }

    /** 결정할 수 있는지 본 뒤 요청한 사람 → 요청 순서로 잠급니다. 잠근 뒤의 상태로 판단한다. */
    private SpaceJoinRequest lockForDecision(AuthenticatedMember loginMember, long requestId) {
        SpaceAccess access = access(loginMember);
        SpaceJoinRequestRepository.Target target = requestRepository.findTarget(requestId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SPACE_JOIN_REQUEST_NOT_FOUND));
        if (!access.isSuperAdmin() && !access.canRead(target.getScopeKey())) {
            // 공간 밖 사람에게 「공간 없음」으로 답하면 「요청 없음」과 달라, 번호를 넣어 보며 요청이 있는지 알아낸다.
            throw new BusinessException(ErrorCode.SPACE_JOIN_REQUEST_NOT_FOUND);
        }
        requireDecider(access, target.getScopeKey());
        memberRepository.findByIdForUpdate(target.getMemberId());
        return requestRepository.findByIdForUpdate(requestId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SPACE_JOIN_REQUEST_NOT_FOUND));
    }

    private SpaceJoinRequestResponse response(SpaceJoinRequest request) {
        String decider = request.decidedBy() == null
                ? null : memberRepository.findById(request.decidedBy()).map(Member::getName).orElse(null);
        return SpaceJoinRequestResponse.of(request, decider);
    }

    /** 그 공간의 관리자나 최고관리자인지 봅니다. 구성원에게는 403, 들어가 있지 않은 사람에게는 공간을 알리지 않는다. */
    private static void requireDecider(SpaceAccess access, String scopeKey) {
        if (access.isSuperAdmin() || access.canManage(scopeKey)) {
            return;
        }
        if (access.canRead(scopeKey)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "공간 관리자만 들어가기 요청을 처리할 수 있습니다.");
        }
        throw new BusinessException(ErrorCode.SPACE_NOT_FOUND);
    }

    private static String decidedMessage(SpaceJoinRequest request) {
        return request.status() == SpaceJoinRequestStatus.APPROVED
                ? "이미 승인한 요청입니다." : "이미 거절한 요청입니다.";
    }

    private static String statusOf(boolean joined, SpaceJoinRequest request) {
        if (joined) {
            return "member";
        }
        if (request == null || request.status() == SpaceJoinRequestStatus.APPROVED) {
            return "none";
        }
        return request.status().apiValue();
    }

    /** 숨긴 공간이라도 기다리는 요청이나 아직 보지 않은 결과는 본인에게 보여 준다. */
    private static boolean stillToShow(SpaceJoinRequest request) {
        return request != null && (request.isPending() || request.hasUnseenResult());
    }

    /** 로그인할 수 있는 관리자만 이름순으로 적는다. 막힌 계정에게 물어볼 수는 없다. */
    private static List<SpaceManagerResponse> managersOf(List<SpaceMember> members, Map<Long, Member> people) {
        return members.stream()
                .filter(SpaceMember::isManager)
                .map(member -> people.get(member.memberId()))
                .filter(member -> member != null && member.isLoginAllowed())
                .sorted(Comparator.comparing(Member::getName))
                .map(member -> new SpaceManagerResponse(String.valueOf(member.getId()), member.getName()))
                .toList();
    }

    private Map<Long, String> namesOf(Collection<Long> memberIds) {
        return memberRepository.findAllById(memberIds).stream()
                .collect(Collectors.toMap(Member::getId, Member::getName));
    }

    private SpaceAccess access(AuthenticatedMember loginMember) {
        return spaceAccessPolicy.resolve(requireLogin(loginMember));
    }

    private static long requireLogin(AuthenticatedMember loginMember) {
        if (loginMember == null || loginMember.memberId() == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        return loginMember.memberId();
    }
}
