package com.ajt.backend.domain.document.service;

import com.ajt.backend.domain.activity.ActivityAction;
import com.ajt.backend.domain.activity.ActivityLogService;
import com.ajt.backend.domain.document.api.VersionFilesSummary;
import com.ajt.backend.domain.document.api.VersionRetentionResponse;
import com.ajt.backend.domain.document.model.VersionRetention;
import com.ajt.backend.domain.document.repository.DocumentVersionRepository;
import com.ajt.backend.domain.document.repository.VersionRetentionRepository;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import com.ajt.backend.global.time.CompanyTime;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 옛 버전의 파일을 자료마다 몇 개까지 남길지 정합니다. 실제로 지우는 일은 {@link VersionFileCleanup} 이 한다.
 *
 * <p>개수와 용량만 보여 준다. 최고관리자도 들어가지 않은 공간의 자료는 볼 수 없으므로 이름은 보여 주지 않는다.
 */
@Service
public class VersionRetentionService {

    /** 개수를 넘어도 이만큼 지나지 않은 파일은 남깁니다. 하루에 여러 번 고쳤다고 지난주 파일이 사라지면 안 된다. */
    static final Duration MINIMUM_AGE = Duration.ofDays(30);

    private static final int MAX_KEEP_COUNT = 100;

    private final VersionRetentionRepository retentionRepository;
    private final DocumentVersionRepository versionRepository;
    private final MemberRepository memberRepository;
    private final SpaceAccessPolicy spaceAccessPolicy;
    private final ActivityLogService activityLog;
    private final TransactionTemplate transaction;

    public VersionRetentionService(
            VersionRetentionRepository retentionRepository,
            DocumentVersionRepository versionRepository,
            MemberRepository memberRepository,
            SpaceAccessPolicy spaceAccessPolicy,
            ActivityLogService activityLog,
            PlatformTransactionManager transactionManager
    ) {
        this.retentionRepository = retentionRepository;
        this.versionRepository = versionRepository;
        this.memberRepository = memberRepository;
        this.spaceAccessPolicy = spaceAccessPolicy;
        this.activityLog = activityLog;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Transactional(readOnly = true)
    public VersionRetentionResponse find(AuthenticatedMember loginMember) {
        requireSuperAdmin(loginMember);
        return toResponse(retentionRepository.find().orElse(null));
    }

    /** 이 개수로 정하면 지울 파일입니다. 지운 파일은 되살릴 수 없어 정하기 전에 보여 준다. */
    @Transactional(readOnly = true)
    public VersionFilesSummary preview(AuthenticatedMember loginMember, int keepCount) {
        requireSuperAdmin(loginMember);
        requireValid(keepCount);
        return versionRepository.summarizeExpiredFiles(keepCount, replacedBefore(Instant.now()));
    }

    /**
     * 남길 개수를 정합니다.
     *
     * <p>정리가 돌고 있으면 지우는 중인 자료가 끝나기를 기다린다. 그래서 「모두 보관」으로 바꾸고 나면 더 지우지 않는다.
     *
     * <p>처음 정할 때는 아직 행이 없어 잠글 것이 없다. 두 사람이 함께 처음 저장하면 둘 다 행을 새로 만들려 하고, 늦은
     * 쪽은 기본 키에 걸린다. 그때는 먼저 만든 행이 있으므로 한 번 더 해서 그 행을 잠그고 바꾼다. 둘 다 저장되고 나중에
     * 저장한 값이 남는다.
     *
     * @param keepCount {@code null} 이면 모두 보관한다
     */
    public VersionRetentionResponse change(AuthenticatedMember loginMember, Integer keepCount) {
        try {
            return transaction.execute(status -> changeLocked(loginMember, keepCount));
        } catch (DataIntegrityViolationException firstSavesCollided) {
            return transaction.execute(status -> changeLocked(loginMember, keepCount));
        }
    }

    private VersionRetentionResponse changeLocked(AuthenticatedMember loginMember, Integer keepCount) {
        requireSuperAdmin(loginMember);
        if (keepCount != null) {
            requireValid(keepCount);
        }
        VersionRetention retention = retentionRepository.findForUpdate().orElseGet(VersionRetention::new);
        if (!Objects.equals(retention.keepCount(), keepCount)) {
            activityLog.record(loginMember.memberId(), ActivityAction.VERSION_RETENTION_CHANGED, null, "옛 버전 보관",
                    "%s → %s".formatted(describe(retention.keepCount()), describe(keepCount)));
            retention.change(keepCount, loginMember.memberId());
            retention = retentionRepository.saveAndFlush(retention);
        }
        return toResponse(retention);
    }

    /**
     * {@code asOf} 에 보면 이보다 먼저 바뀐 옛 버전이 지울 만큼 오래됐습니다. 그날 0시(회사 시간)에서 30일 전이라 하루
     * 안에서는 언제 봐도 같다. 미리보기와 저장이 몇 분 차이 나도 기준이 달라지지 않는다.
     */
    static Instant replacedBefore(Instant asOf) {
        return CompanyTime.startOfDay(LocalDate.ofInstant(asOf, CompanyTime.zone())).minus(MINIMUM_AGE);
    }

    /**
     * 정리가 쓰는 기준입니다. 설정을 바꾼 뒤 하루 동안은 바꾼 날로 본다 — 정리는 하루 한 번이라 저장하고 많게는 하루 뒤에
     * 도는데, 그날로 보면 저장하기 전에 보여 준 것보다 더 지운다. 그 뒤로는 날마다 30일을 넘긴 것을 지운다.
     */
    static Instant cleanupCutoff(VersionRetention retention, Instant now) {
        Instant changedAt = retention.updatedAt();
        boolean justChanged = changedAt != null && changedAt.isAfter(now.minus(Duration.ofDays(1)));
        return replacedBefore(justChanged ? changedAt : now);
    }

    private VersionRetentionResponse toResponse(VersionRetention retention) {
        boolean changedBefore = retention != null && retention.updatedAt() != null;
        return new VersionRetentionResponse(
                retention == null ? null : retention.keepCount(),
                (int) MINIMUM_AGE.toDays(),
                versionRepository.summarizeStoredFiles(),
                changedBefore ? memberRepository.findById(retention.updatedBy()).map(Member::getName).orElse(null) : null,
                changedBefore ? retention.updatedAt() : null);
    }

    private void requireSuperAdmin(AuthenticatedMember loginMember) {
        if (loginMember == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        if (!spaceAccessPolicy.resolve(loginMember.memberId()).isSuperAdmin()) {
            throw new BusinessException(ErrorCode.ADMIN_PERMISSION_REQUIRED, "옛 버전 보관은 최고관리자만 정할 수 있습니다.");
        }
    }

    private static void requireValid(int keepCount) {
        if (keepCount < 1 || keepCount > MAX_KEEP_COUNT) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "남길 개수는 1개에서 100개까지 정할 수 있습니다.");
        }
    }

    private static String describe(Integer keepCount) {
        return keepCount == null ? "모두 보관" : "최근 %d개만 남기기".formatted(keepCount);
    }
}
