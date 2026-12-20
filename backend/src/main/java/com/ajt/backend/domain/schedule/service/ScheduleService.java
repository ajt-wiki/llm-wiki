package com.ajt.backend.domain.schedule.service;

import com.ajt.backend.domain.schedule.api.ScheduleCreateRequest;
import com.ajt.backend.domain.schedule.api.ScheduleCreateResponse;
import com.ajt.backend.domain.schedule.api.ScheduleDetailResponse;
import com.ajt.backend.domain.schedule.api.ScheduleListResponse;
import com.ajt.backend.domain.schedule.api.ScheduleUpdateRequest;
import com.ajt.backend.domain.schedule.model.Schedule;
import com.ajt.backend.domain.schedule.model.ScheduleStatus;
import com.ajt.backend.domain.schedule.model.ScheduleVisibility;
import com.ajt.backend.domain.schedule.repository.ScheduleRepository;
import com.ajt.backend.domain.schedule.storage.ScheduleSourceFileStorage;
import com.ajt.backend.domain.space.SpaceAccess;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import com.ajt.backend.global.time.CompanyTime;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * SCH 일정 생성/조회 서비스입니다.
 * 누가 보고 고치는지는 {@link ScheduleAccessPolicy} 가 판정합니다.
 */
@Service
@RequiredArgsConstructor
public class ScheduleService {

    private final ScheduleRepository scheduleRepository;
    private final ScheduleSourceFileStorage scheduleSourceFileStorage;
    private final SpaceAccessPolicy spaceAccessPolicy;
    private final ScheduleAccessPolicy accessPolicy;

    /**
     * SCH-CREATE 수동/개인 일정 생성입니다.
     * space는 공간 관리자, all은 최고관리자, personal은 본인이 생성하며 즉시 approved 상태가 됩니다.
     */
    @Transactional
    public ScheduleCreateResponse create(AuthenticatedMember loginMember, ScheduleCreateRequest request) {
        requireAuthenticated(loginMember);
        ScheduleVisibility visibility = parseVisibility(request.visibilityType());
        List<String> scopeKeys = accessPolicy.requirePublishable(
                visibility, request.scopeKeys(), List.of(), access(loginMember), ErrorCode.INVALID_SCHEDULE);
        validatePeriod(request.startAt(), request.endAt());

        Schedule schedule = Schedule.create(
                loginMember.memberId(),
                requireTitle(request.title()),
                request.content(),
                request.targetText(),
                request.location(),
                visibility,
                request.startAt(),
                request.endAt()
        );
        schedule.publishTo(scopeKeys);

        return ScheduleCreateResponse.from(scheduleRepository.save(schedule));
    }

    /**
     * SCH-DETAIL 일정 상세 조회입니다.
     * 존재하지 않거나 접근 권한이 없는 일정은 존재 여부를 숨기기 위해 동일하게 404로 처리합니다.
     */
    @Transactional(readOnly = true)
    public ScheduleDetailResponse getDetail(AuthenticatedMember loginMember, long scheduleId) {
        requireAuthenticated(loginMember);
        Schedule schedule = scheduleRepository.findById(scheduleId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SCHEDULE_NOT_FOUND));
        SpaceAccess access = access(loginMember);
        if (!accessPolicy.canRead(schedule, loginMember.memberId(), access)) {
            throw new BusinessException(ErrorCode.SCHEDULE_NOT_FOUND);
        }
        return toDetail(loginMember, schedule, access);
    }

    /**
     * SCH-LIST 일정 목록 조회입니다.
     * 기간·상태·공개유형은 쿼리로 거르고, 볼 수 있는지와 공간 포함 여부는 조회 후 필터링합니다.
     */
    @Transactional(readOnly = true)
    public ScheduleListResponse list(
            AuthenticatedMember loginMember,
            String startDate,
            String endDate,
            String status,
            String visibilityType,
            String scopeKey
    ) {
        // TODO(스케일 검토): 계약상 목록은 페이지네이션이 없어 최대 1년 기간 내 전체를 반환한다.
        //  또한 권한/공간 필터는 조회 후 인메모리로 거른다(공간 목록은 BatchSize로 모아 읽는다).
        //  기간 내 일정이 대량이면 성능 이슈 가능 → 데이터 증가 시 페이지네이션/DB 필터 도입 검토.
        requireAuthenticated(loginMember);

        // 수정(S15P11B106-146): status를 기간보다 먼저 파싱한다. draft 목록은 관리자 검수 대기 목록 성격이라
        //   기간 없이도 조회할 수 있어야 하므로, 기간 필수 검사보다 status 판단이 앞서야 한다.
        ScheduleStatus statusFilter = parseStatusFilter(status);
        ScheduleVisibility visibilityFilter = parseVisibilityFilter(visibilityType);

        SpaceAccess access = access(loginMember);

        // 수정(S15P11B106-146): status=draft이면서 startDate/endDate가 둘 다 비어 있으면 기간 필터를 생략하고
        //   전체 draft를 조회한다. 저장 정책(start_at/end_at 필수, 엔티티 nullable=false)은 그대로이며 조회 조건만 완화한다.
        //   기간이 주어졌거나 status가 draft가 아니면(없음/approved 포함) 기존처럼 기간을 필수로 검사한다.
        //   draft 노출은 아래 canRead가 관리자에게만 허용하므로(일반 사용자는 걸러져 빈 목록) 권한 정책은 유지된다.
        boolean draftListWithoutRange =
                statusFilter == ScheduleStatus.DRAFT && isBlank(startDate) && isBlank(endDate);

        Specification<Schedule> specification;
        if (draftListWithoutRange) {
            specification = hasStatus(statusFilter, access.managesAnySpace()).and(hasVisibility(visibilityFilter));
        } else {
            LocalDate from = parseDate(startDate);
            LocalDate to = parseDate(endDate);
            if (from.isAfter(to)) {
                throw new BusinessException(ErrorCode.INVALID_SCHEDULE_RANGE, "조회 시작일이 종료일보다 늦습니다.");
            }
            if (to.isAfter(from.plusYears(1))) {
                throw new BusinessException(ErrorCode.INVALID_SCHEDULE_RANGE, "일정 조회 기간은 최대 1년입니다.");
            }
            // 날짜는 회사 시간의 하루로 읽는다. UTC 로 자르면 한국 시간 아침 9시 전 일정이 첫날에서 빠진다.
            Instant windowStart = CompanyTime.startOfDay(from);
            Instant windowEndExclusive = CompanyTime.endOfDayExclusive(to);
            specification = withinRange(windowStart, windowEndExclusive)
                    .and(hasStatus(statusFilter, access.managesAnySpace()))
                    .and(hasVisibility(visibilityFilter));
        }

        List<Schedule> schedules = scheduleRepository.findAll(
                specification, Sort.by(Sort.Order.asc("startAt"), Sort.Order.asc("id")));

        List<Schedule> visible = schedules.stream()
                .filter(schedule -> accessPolicy.canRead(schedule, loginMember.memberId(), access))
                .filter(schedule -> isBlank(scopeKey) || schedule.scopeKeys().contains(scopeKey.trim()))
                .toList();

        return ScheduleListResponse.from(
                visible, schedule -> accessPolicy.canManage(schedule, loginMember.memberId(), access));
    }

    /**
     * SCH-UPDATE 일정 수정입니다.
     * 전달한 필드만 반영합니다.
     */
    @Transactional
    public ScheduleDetailResponse update(AuthenticatedMember loginMember, long scheduleId, ScheduleUpdateRequest request) {
        requireAuthenticated(loginMember);
        // 수정(S15P11B106-87): 저장 직전 짧은 쓰기 락으로 읽어 동시 수정을 직렬화한다(화면 진입부터 잡지 않음).
        Schedule schedule = scheduleRepository.findByIdForUpdate(scheduleId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SCHEDULE_NOT_FOUND));
        SpaceAccess access = access(loginMember);
        requireManageable(loginMember, schedule, access);

        // 수정(S15P11B106-87): 클라이언트가 마지막으로 조회한 updatedAt(expectedUpdatedAt)을 보냈으면, 락으로 읽은
        //   현재 값과 비교해 다르면 409로 거절한다(먼저 저장한 요청이 이기고 오래된 화면의 덮어쓰기를 막음).
        //   토큰을 보내지 않은 요청은 기존과 동일하게 처리한다(프론트 배포 지연 대비 하위 호환).
        if (request.expectedUpdatedAt() != null
                && !request.expectedUpdatedAt().equals(schedule.updatedAt())) {
            throw new BusinessException(ErrorCode.SCHEDULE_VERSION_CONFLICT);
        }

        ScheduleVisibility newVisibility = request.visibilityTypePresent()
                ? parseVisibility(request.visibilityType())
                : schedule.visibilityType();
        List<String> newScopeKeys = resolveUpdatedScopeKeys(schedule, request, newVisibility, access);
        String newTitle = request.titlePresent() ? requireTitle(request.title()) : schedule.title();
        String newContent = request.contentPresent() ? request.content() : schedule.content();
        String newTargetText = request.targetTextPresent() ? request.targetText() : schedule.targetText();
        String newLocation = request.locationPresent() ? request.location() : schedule.location();
        Instant newStart = request.startAtPresent() ? requireInstant(request.startAt(), "시작 시각") : schedule.startAt();
        Instant newEnd = request.endAtPresent() ? requireInstant(request.endAt(), "종료 시각") : schedule.endAt();

        try {
            schedule.update(newTitle, newContent, newTargetText, newLocation, newVisibility, newStart, newEnd);
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(ErrorCode.INVALID_SCHEDULE, exception.getMessage());
        }
        schedule.publishTo(newScopeKeys);
        // 수정(S15P11B106-87): flush로 @PreUpdate를 즉시 실행해 updatedAt(동시성 토큰)을 갱신한 뒤 응답을 만든다.
        //   그래야 수정 성공 응답의 updatedAt이 실제 저장값과 같아, 프론트가 그 값을 다음 수정 요청에 그대로 쓸 수 있다.
        scheduleRepository.flush();
        return toDetail(loginMember, schedule, access);
    }

    /**
     * SCH-APPROVE 일정 draft 승인입니다. (공개할 공간의 관리자)
     * draft가 아니면 409로 거절합니다.
     */
    @Transactional
    public ScheduleDetailResponse approve(AuthenticatedMember loginMember, long scheduleId) {
        requireAuthenticated(loginMember);
        Schedule schedule = scheduleRepository.findById(scheduleId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SCHEDULE_NOT_FOUND));
        SpaceAccess access = access(loginMember);
        requireManageable(loginMember, schedule, access);
        try {
            schedule.approve();
        } catch (IllegalStateException exception) {
            throw new BusinessException(ErrorCode.INVALID_SCHEDULE_STATUS, exception.getMessage());
        }
        return toDetail(loginMember, schedule, access);
    }

    /**
     * SCH-DELETE 일정 하드 삭제(= draft 거부)입니다.
     * 원본문서에서 추출된 마지막 일정이 삭제되면 원본·파싱 파일도 정리합니다.
     */
    @Transactional
    public void delete(AuthenticatedMember loginMember, long scheduleId) {
        requireAuthenticated(loginMember);
        Schedule schedule = scheduleRepository.findById(scheduleId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SCHEDULE_NOT_FOUND));
        requireManageable(loginMember, schedule, access(loginMember));

        erase(schedule);
    }

    /** 공간을 지울 때 부릅니다. 다른 공간에도 공개한 일정은 남기고, 이 공간에만 있던 일정은 지운다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void removeSpace(String scopeKey) {
        for (Schedule schedule : scheduleRepository.findAllInSpace(scopeKey)) {
            List<String> remaining = schedule.scopeKeys().stream().filter(key -> !key.equals(scopeKey)).toList();
            if (remaining.isEmpty()) {
                erase(schedule);
            } else {
                schedule.publishTo(remaining);
            }
        }
        scheduleRepository.flush();
    }

    private void erase(Schedule schedule) {
        String sourceGroupKey = schedule.sourceGroupKey();

        scheduleRepository.delete(schedule);

        if (sourceGroupKey != null) {
            scheduleRepository.flush();
            if (scheduleRepository.countBySourceGroupKey(sourceGroupKey) == 0) {
                deleteSourceFiles(sourceGroupKey);
            }
        }
    }

    /**
     * SCH-SOURCE 일정 원본문서 다운로드입니다. (공개한 공간의 관리자)
     * 원본에는 일정보다 많은 내용이 들어 있어 일정을 볼 수 있는 것만으로는 받지 못합니다(FR-SCH-009).
     * 수동·개인 일정처럼 원본이 없으면 404로 처리합니다.
     */
    @Transactional(readOnly = true)
    public ScheduleSourceFile getSourceFile(AuthenticatedMember loginMember, long scheduleId) {
        requireAuthenticated(loginMember);
        Schedule schedule = scheduleRepository.findById(scheduleId)
                .orElseThrow(() -> new BusinessException(ErrorCode.SCHEDULE_NOT_FOUND));
        requireManageable(loginMember, schedule, access(loginMember));
        if (!schedule.hasSourceDocument()) {
            throw new BusinessException(ErrorCode.SCHEDULE_NOT_FOUND);
        }
        Resource resource = scheduleSourceFileStorage.load(schedule.sourceOriginalPath());
        return new ScheduleSourceFile(resource, schedule.sourceOriginalFileName());
    }

    /**
     * 같은 원본문서에서 나온 마지막 일정이 사라질 때 원본·파싱 파일을 정리합니다.
     */
    private void deleteSourceFiles(String sourceGroupKey) {
        if (sourceGroupKey == null) {
            return;
        }
        try {
            scheduleSourceFileStorage.deleteSourceGroup(sourceGroupKey);
        } catch (IOException ignored) {
            // 파일 정리 실패는 삭제 트랜잭션을 되돌리지 않는다.
        }
    }

    private List<String> resolveUpdatedScopeKeys(
            Schedule schedule,
            ScheduleUpdateRequest request,
            ScheduleVisibility newVisibility,
            SpaceAccess access
    ) {
        List<String> current = schedule.scopeKeys();
        List<String> requested = newVisibility == ScheduleVisibility.SPACE && !request.scopeKeysPresent()
                ? current
                : request.scopeKeys();
        return accessPolicy.requirePublishable(
                newVisibility, requested, current, access, ErrorCode.INVALID_SCHEDULE);
    }

    private SpaceAccess access(AuthenticatedMember loginMember) {
        return spaceAccessPolicy.resolve(loginMember.memberId());
    }

    /** 볼 수는 있지만 고칠 수 없으면 403, 볼 수도 없으면 있는지조차 알리지 않고 404 입니다. */
    private void requireManageable(AuthenticatedMember loginMember, Schedule schedule, SpaceAccess access) {
        if (accessPolicy.canManage(schedule, loginMember.memberId(), access)) {
            return;
        }
        throw new BusinessException(accessPolicy.canRead(schedule, loginMember.memberId(), access)
                ? ErrorCode.ADMIN_PERMISSION_REQUIRED
                : ErrorCode.SCHEDULE_NOT_FOUND);
    }

    private ScheduleDetailResponse toDetail(
            AuthenticatedMember loginMember, Schedule schedule, SpaceAccess access
    ) {
        return ScheduleDetailResponse.from(
                schedule, accessPolicy.canManage(schedule, loginMember.memberId(), access));
    }

    private Instant requireInstant(Instant value, String label) {
        if (value == null) {
            throw new BusinessException(ErrorCode.INVALID_SCHEDULE, label + "은(는) 비울 수 없습니다.");
        }
        return value;
    }

    private String fileNameOf(String path) {
        int separator = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return path.substring(separator + 1);
    }

    private Specification<Schedule> withinRange(Instant windowStart, Instant windowEndExclusive) {
        return (root, query, cb) -> cb.and(
                cb.lessThan(root.<Instant>get("startAt"), windowEndExclusive),
                cb.greaterThanOrEqualTo(root.<Instant>get("endAt"), windowStart));
    }

    private Specification<Schedule> hasStatus(ScheduleStatus statusFilter, boolean includeDrafts) {
        return (root, query, cb) -> {
            if (statusFilter != null) {
                return cb.equal(root.get("status"), statusFilter);
            }
            if (!includeDrafts) {
                return cb.equal(root.get("status"), ScheduleStatus.APPROVED);
            }
            return cb.conjunction();
        };
    }

    private Specification<Schedule> hasVisibility(ScheduleVisibility visibilityFilter) {
        return (root, query, cb) -> visibilityFilter == null
                ? cb.conjunction()
                : cb.equal(root.get("visibilityType"), visibilityFilter);
    }

    private ScheduleVisibility parseVisibility(String visibilityType) {
        try {
            return ScheduleVisibility.fromApiValue(visibilityType);
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(ErrorCode.INVALID_SCHEDULE, exception.getMessage());
        }
    }

    private ScheduleStatus parseStatusFilter(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return ScheduleStatus.fromApiValue(value);
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(ErrorCode.INVALID_SCHEDULE, exception.getMessage());
        }
    }

    private ScheduleVisibility parseVisibilityFilter(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return ScheduleVisibility.fromApiValue(value);
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(ErrorCode.INVALID_SCHEDULE, exception.getMessage());
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_SCHEDULE_RANGE, "조회 기간을 입력해주세요.");
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException exception) {
            throw new BusinessException(ErrorCode.INVALID_SCHEDULE_RANGE, "조회 기간 형식이 올바르지 않습니다.");
        }
    }

    private void validatePeriod(Instant startAt, Instant endAt) {
        if (endAt.isBefore(startAt)) {
            throw new BusinessException(ErrorCode.INVALID_SCHEDULE, "종료 시각은 시작 시각 이후여야 합니다.");
        }
    }

    private String requireTitle(String title) {
        if (title == null || title.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_SCHEDULE, "제목을 입력해주세요.");
        }
        return title.trim();
    }

    private void requireAuthenticated(AuthenticatedMember loginMember) {
        if (loginMember == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
    }
}
