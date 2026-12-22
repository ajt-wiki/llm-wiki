package com.ajt.backend.domain.schedule.service;

import com.ajt.backend.domain.schedule.api.ScheduleSourceUploadResponse;
import com.ajt.backend.domain.schedule.model.Schedule;
import com.ajt.backend.domain.schedule.model.ScheduleVisibility;
import com.ajt.backend.domain.schedule.repository.ScheduleRepository;
import com.ajt.backend.domain.schedule.storage.ScheduleSourceFileStorage;
import com.ajt.backend.domain.space.SpaceAccessPolicy;
import com.ajt.backend.global.ai.client.AiClient;
import com.ajt.backend.global.ai.client.AiClientException;
import com.ajt.backend.global.ai.client.ScheduleExtractionRequest;
import com.ajt.backend.global.ai.client.ScheduleExtractionResponse;
import com.ajt.backend.global.ai.client.SourceParseRequest;
import com.ajt.backend.global.ai.client.SourceParseResponse;
import com.ajt.backend.global.ai.client.SourceType;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import com.ajt.backend.global.text.TextLimit;
import com.ajt.backend.global.file.UploadFileType;
import java.io.IOException;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * SCH-SOURCE-UPLOAD 일정 원본문서 업로드와 일정 추출입니다. (관리자 전용)
 * 원본을 저장한 뒤 FastAPI 파싱과 일정 추출을 순서대로 호출하고, 추출된 일정을 draft로 저장합니다.
 */
@Service
@RequiredArgsConstructor
public class ScheduleSourceService {

    private static final Logger log = LoggerFactory.getLogger(ScheduleSourceService.class);
    private static final String UNTITLED_SCHEDULE = "제목 없는 일정";
    private static final long MAX_FILE_SIZE = 20L * 1024 * 1024;
    /** 확장자별로 받는 형식. 첫 값이 대표 형식이다(브라우저가 형식을 비워 보내면 이것으로 알린다). */
    private static final Map<String, List<String>> ALLOWED_MIME_TYPES = Map.of(
            "txt", List.of("text/plain"),
            "md", List.of("text/markdown", "text/plain"),
            "pdf", List.of("application/pdf"),
            "docx", List.of("application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
            "csv", List.of("text/csv", "text/plain", "application/vnd.ms-excel"),
            "xlsx", List.of("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    );
    private static final Set<ScheduleVisibility> ALLOWED_VISIBILITIES =
            Set.of(ScheduleVisibility.ALL, ScheduleVisibility.SPACE);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ScheduleRepository scheduleRepository;
    private final ScheduleSourceFileStorage sourceFileStorage;
    private final AiClient aiClient;
    private final SpaceAccessPolicy spaceAccessPolicy;
    private final ScheduleAccessPolicy accessPolicy;

    /**
     * 원본문서를 저장하고 파싱·추출을 동기로 처리합니다.
     * 외부 호출이 최대 180초까지 걸릴 수 있어 트랜잭션 밖에서 수행하고, 저장은 draft 일괄 저장 한 번으로 끝냅니다.
     * 추출된 일정이 없으면 원본·파싱 파일을 지우고 no_schedule을 반환합니다.
     */
    public ScheduleSourceUploadResponse upload(
            AuthenticatedMember loginMember,
            MultipartFile uploaded,
            String visibilityType,
            List<String> requestedScopeKeys
    ) {
        if (loginMember == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        MultipartFile file = validateFile(uploaded);
        ScheduleVisibility visibility = parseVisibility(visibilityType);
        List<String> scopeKeys = accessPolicy.requirePublishable(
                visibility, requestedScopeKeys, List.of(),
                spaceAccessPolicy.resolve(loginMember.memberId()), ErrorCode.INVALID_SCHEDULE_SOURCE);

        String sourceGroupKey = generateSourceGroupKey();
        String originalPath = storeOriginal(sourceGroupKey, file);

        try {
            String parsedMarkdown = parseSource(sourceGroupKey, originalPath, file);
            String parsedPath = storeParsedMarkdown(sourceGroupKey, parsedMarkdown);
            List<ScheduleExtractionResponse.ExtractedSchedule> extracted =
                    extractSchedules(sourceGroupKey, parsedMarkdown);

            if (extracted.isEmpty()) {
                deleteSourceGroupQuietly(sourceGroupKey);
                return ScheduleSourceUploadResponse.noSchedule(sourceGroupKey);
            }

            List<Schedule> drafts = toDrafts(
                    loginMember, extracted, visibility, scopeKeys,
                    sourceGroupKey, originalPath, file.getOriginalFilename(), parsedPath);
            return ScheduleSourceUploadResponse.extracted(sourceGroupKey, scheduleRepository.saveAll(drafts));
        } catch (RuntimeException exception) {
            // 파싱·추출·저장 중 실패하면 참조되지 않는 원본·파싱 파일이 남으므로 함께 정리한다.
            deleteSourceGroupQuietly(sourceGroupKey);
            throw exception;
        }
    }

    private String parseSource(String sourceGroupKey, String originalPath, MultipartFile file) {
        try {
            SourceParseResponse response = aiClient.parseSource(new SourceParseRequest(
                    UUID.randomUUID().toString(),
                    SourceType.SCHEDULE,
                    sourceGroupKey,
                    sourceFileStorage.load(originalPath),
                    file.getOriginalFilename(),
                    file.getContentType()
            ));
            return response.parsedMarkdown();
        } catch (AiClientException exception) {
            throw mapAiFailure(exception);
        }
    }

    private List<ScheduleExtractionResponse.ExtractedSchedule> extractSchedules(
            String sourceGroupKey,
            String parsedMarkdown
    ) {
        try {
            ScheduleExtractionResponse response = aiClient.extractSchedules(new ScheduleExtractionRequest(
                    sourceGroupKey,
                    parsedMarkdown,
                    // 추출에는 공개 범위가 쓰이지 않는다. 계약상 필수라 고정값만 보내고 실제 공간은 알리지 않는다.
                    "all",
                    List.of()
            ));
            return response.schedules();
        } catch (AiClientException exception) {
            throw mapAiFailure(exception);
        }
    }

    /**
     * AI 파싱·일정 추출 호출 실패를 사용자 응답으로 매핑합니다(S15P11B106-101).
     *
     * <p>AI 서버 미가동/연결 실패·타임아웃은 일시적 이용 불가이므로 503(AI_SERVER_UNAVAILABLE)으로
     * 내린다. AI가 응답했으나 처리에 실패한 경우는 원래 예외를 그대로 두어 기존 500(서버 오류)으로
     * 수렴시킨다 — "연결 불가"와 "AI 처리 실패"를 구분한다.
     */
    private RuntimeException mapAiFailure(AiClientException exception) {
        // 화면에는 이유가 나가지 않으므로 여기서 남긴다.
        log.warn("AI 로 일정을 읽지 못했습니다: failureType={}, code={}, reason={}",
                exception.failureType(), exception.upstreamCode(), exception.upstreamMessage());
        if (exception.failureType().isServerUnavailable()) {
            return new BusinessException(ErrorCode.AI_SERVER_UNAVAILABLE);
        }
        return exception;
    }

    /**
     * 추출 결과를 draft 일정으로 만듭니다.
     * 공개 범위와 공간은 업로드 요청에서 검증한 값을 사용하고 추출 응답의 값은 신뢰하지 않습니다.
     */
    private List<Schedule> toDrafts(
            AuthenticatedMember loginMember,
            List<ScheduleExtractionResponse.ExtractedSchedule> extracted,
            ScheduleVisibility visibility,
            List<String> scopeKeys,
            String sourceGroupKey,
            String originalPath,
            String originalFileName,
            String parsedPath
    ) {
        List<Schedule> drafts = new ArrayList<>();
        for (ScheduleExtractionResponse.ExtractedSchedule item : extracted) {
            Schedule draft;
            try {
                // 제목·대상·장소는 AI 가 뽑은 글이라 칸보다 길 수 있다. 넘치면 파일 하나가 통째로 실패하므로 칸에 맞추고,
                // 사람은 확인할 일정에서 고친다.
                draft = Schedule.draft(
                        loginMember.memberId(),
                        draftTitle(item.title()),
                        item.content(),
                        TextLimit.cut(item.targetText(), 500),
                        TextLimit.cut(item.location(), 200),
                        visibility,
                        item.startAtInstant(),
                        item.endAtInstant()
                );
            } catch (IllegalArgumentException exception) {
                throw new BusinessException(ErrorCode.INVALID_SCHEDULE_SOURCE, exception.getMessage());
            }
            draft.publishTo(scopeKeys);
            draft.linkSource(sourceGroupKey, originalPath, originalFileName, parsedPath);
            drafts.add(draft);
        }
        return drafts;
    }

    /** AI 가 제목을 비워 보내면 「제목 없는 일정」으로 남긴다. 사람이 확인할 일정에서 제목을 고친다. */
    private static String draftTitle(String aiTitle) {
        if (aiTitle == null || aiTitle.isBlank()) {
            return UNTITLED_SCHEDULE;
        }
        return TextLimit.cut(aiTitle.strip(), 200);
    }

    private String storeOriginal(String sourceGroupKey, MultipartFile file) {
        try {
            return sourceFileStorage.storeOriginal(sourceGroupKey, file);
        } catch (IOException exception) {
            throw new IllegalStateException("일정 원본문서를 저장하지 못했습니다.", exception);
        }
    }

    private String storeParsedMarkdown(String sourceGroupKey, String parsedMarkdown) {
        try {
            return sourceFileStorage.storeParsedMarkdown(sourceGroupKey, parsedMarkdown);
        } catch (IOException exception) {
            throw new IllegalStateException("일정 원본문서 파싱 결과를 저장하지 못했습니다.", exception);
        }
    }

    private void deleteSourceGroupQuietly(String sourceGroupKey) {
        try {
            sourceFileStorage.deleteSourceGroup(sourceGroupKey);
        } catch (IOException ignored) {
            // 파일 정리 실패는 업로드 결과를 바꾸지 않는다.
        }
    }

    /**
     * 같은 날 업로드가 겹쳐도 충돌하지 않도록 날짜와 임의 값을 조합합니다.
     */
    private String generateSourceGroupKey() {
        byte[] suffix = new byte[4];
        RANDOM.nextBytes(suffix);
        return "schedule-source-%s-%s".formatted(
                LocalDate.now(ZoneOffset.UTC).toString().replace("-", ""),
                HexFormat.of().formatHex(suffix)
        );
    }

    /** 형식을 대표 형식으로 맞춘 파일을 돌려준다. 이후에는 이 파일을 쓴다. */
    private MultipartFile validateFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_SCHEDULE_SOURCE, "원본문서 파일을 첨부해야 합니다.");
        }
        if (file.getSize() > MAX_FILE_SIZE) {
            throw new BusinessException(ErrorCode.INVALID_SCHEDULE_SOURCE, "파일당 최대 크기는 20MB입니다.");
        }
        if (UploadFileType.isNameTooLong(file)) {
            throw new BusinessException(ErrorCode.INVALID_SCHEDULE_SOURCE, UploadFileType.NAME_TOO_LONG_MESSAGE);
        }
        return UploadFileType.check(file, ALLOWED_MIME_TYPES).orElseThrow(() -> new BusinessException(
                ErrorCode.INVALID_SCHEDULE_SOURCE,
                "TXT, MD, DOCX, PDF, CSV, XLSX 파일만 업로드할 수 있습니다."));
    }

    private ScheduleVisibility parseVisibility(String visibilityType) {
        ScheduleVisibility visibility;
        try {
            visibility = ScheduleVisibility.fromApiValue(visibilityType);
        } catch (IllegalArgumentException exception) {
            throw new BusinessException(ErrorCode.INVALID_SCHEDULE_SOURCE, exception.getMessage());
        }
        if (!ALLOWED_VISIBILITIES.contains(visibility)) {
            throw new BusinessException(
                    ErrorCode.INVALID_SCHEDULE_SOURCE,
                    "일정 원본문서는 all 또는 space 공개 범위만 지정할 수 있습니다.");
        }
        return visibility;
    }
}
