package com.ajt.backend.global.ai.client;

import com.ajt.backend.global.error.FieldErrorResponse;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.ObjectMapper;

public class RestClientAiClient implements AiClient {

    private static final Logger log = LoggerFactory.getLogger(RestClientAiClient.class);

    private static final String SOURCE_PARSE_PATH = "/internal/v1/source-parses";
    private static final String SCHEDULE_EXTRACTION_PATH = "/internal/v1/schedule-extractions";
    private static final String WIKI_TRANSFORMATION_PATH = "/internal/v1/wiki-transformations";
    private static final String WIKI_EDIT_PATH = "/internal/v1/wiki-edits";
    private static final String ANSWER_PATH = "/internal/v1/answers";

    private final RestClient restClient;
    private final RestClient scheduleExtractionRestClient;
    private final RestClient wikiRestClient;
    private final AiClientErrorMapper errorMapper;

    public RestClientAiClient(
            RestClient restClient,
            RestClient scheduleExtractionRestClient,
            RestClient wikiRestClient,
            ObjectMapper objectMapper
    ) {
        this.restClient = restClient;
        this.scheduleExtractionRestClient = scheduleExtractionRestClient;
        this.wikiRestClient = wikiRestClient;
        this.errorMapper = new AiClientErrorMapper(objectMapper);
    }

    /**
     * 모든 호출에 같은 클라이언트를 쓰는 생성자입니다. (타임아웃 분리가 필요 없는 테스트용)
     */
    public RestClientAiClient(RestClient restClient, ObjectMapper objectMapper) {
        this(restClient, restClient, restClient, objectMapper);
    }

    @Override
    public SourceParseResponse parseSource(SourceParseRequest request) {
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("requestId", request.requestId());
        body.add("sourceType", request.sourceType().value());
        body.add("sourceId", request.sourceId());
        body.add("file", filePart(request));
        body.add("originalFileName", request.originalFileName());
        body.add("mimeType", request.mimeType());

        try {
            SourceParseResponse response = restClient.post()
                    .uri(SOURCE_PARSE_PATH)
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(body)
                    .retrieve()
                    .onStatus(HttpStatusCode::isError, this::throwMappedHttpError)
                    .body(SourceParseResponse.class);

            return validateResponse(response);
        } catch (RestClientException exception) {
            throw callFailure(exception);
        }
    }

    @Override
    public ScheduleExtractionResponse extractSchedules(ScheduleExtractionRequest request) {
        try {
            ScheduleExtractionResponse response = scheduleExtractionRestClient.post()
                    .uri(SCHEDULE_EXTRACTION_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .onStatus(HttpStatusCode::isError, this::throwMappedHttpError)
                    .body(ScheduleExtractionResponse.class);

            return validateResponse(response);
        } catch (RestClientException exception) {
            throw callFailure(exception);
        }
    }

    @Override
    public WikiTransformationResponse transformWiki(WikiTransformationRequest request) {
        try {
            WikiTransformationResponse response = wikiRestClient.post()
                    .uri(WIKI_TRANSFORMATION_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .onStatus(HttpStatusCode::isError, this::throwMappedHttpError)
                    .body(WikiTransformationResponse.class);

            return validateResponse(response);
        } catch (RestClientException exception) {
            throw callFailure(exception);
        }
    }

    @Override
    public WikiEditResponse editWiki(WikiEditRequest request) {
        try {
            WikiEditResponse response = wikiRestClient.post()
                    .uri(WIKI_EDIT_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .onStatus(HttpStatusCode::isError, this::throwMappedHttpError)
                    .body(WikiEditResponse.class);

            return validateResponse(response);
        } catch (RestClientException exception) {
            throw callFailure(exception);
        }
    }

    @Override
    public AnswerGenerationResponse generateAnswer(AnswerGenerationRequest request) {
        try {
            AnswerGenerationResponse response = restClient.post()
                    .uri(ANSWER_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .onStatus(HttpStatusCode::isError, this::throwMappedHttpError)
                    .body(AnswerGenerationResponse.class);

            return validateResponse(response);
        } catch (RestClientException exception) {
            throw callFailure(exception);
        }
    }

    /**
     * 답변 응답 검증입니다. 출처는 {@code wikiId}·{@code scheduleId} 중 정확히 한쪽만 있어야
     * {@code answer_source}에 저장할 수 있다.
     *
     * <p>수정(S15P11B106-169): {@code questionType}이 이 응답으로 옮겨왔으므로 여기서 함께 본다.
     * 빈 {@code sources}는 <b>정상이다</b> — 근거를 찾지 못한 답변이다 (FR-QNA-004).
     *
     * <p>출처는 답변에 붙는 덧붙임이다. 저장할 곳을 정할 수 없는 출처 한 건 때문에 사용자가 기다린 답변 전체를
     * 버리지 않고 그 한 건만 뺀다. 제목이 빈 출처는 남긴다 — 저장할 때 실제 Wiki·일정 제목으로 채운다.
     */
    private AnswerGenerationResponse validateResponse(AnswerGenerationResponse response) {
        if (response == null
                || isBlank(response.answer())
                || isBlank(response.questionType())
                || response.sources() == null) {
            throw invalidResponse();
        }
        List<AnswerGenerationResponse.Source> usable = response.sources().stream()
                .filter(source -> !isInvalid(source))
                .toList();
        warnDropped("답변 출처", response.sources().size(), usable.size());
        return new AnswerGenerationResponse(response.answer(), usable, response.questionType());
    }

    private boolean isInvalid(AnswerGenerationResponse.Source source) {
        if (source == null) {
            return true;
        }
        if (source.isWiki()) {
            return isBlank(source.wikiId()) || !isBlank(source.scheduleId());
        }
        if (source.isSchedule()) {
            return isBlank(source.scheduleId()) || !isBlank(source.wikiId());
        }
        // 계약에 없는 출처 종류다. 저장할 컬럼을 정할 수 없으므로 잘못된 응답으로 본다.
        return true;
    }

    private HttpEntity<?> filePart(SourceParseRequest request) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(request.mimeType()));
        headers.setContentDispositionFormData("file", request.originalFileName());
        return new HttpEntity<>(request.file(), headers);
    }

    private void throwMappedHttpError(org.springframework.http.HttpRequest request, ClientHttpResponse response)
            throws IOException {
        String responseBody = new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
        throw errorMapper.map(response.getStatusCode(), responseBody);
    }

    private SourceParseResponse validateResponse(SourceParseResponse response) {
        if (response == null
                || isBlank(response.requestId())
                || response.sourceType() == null
                || isBlank(response.sourceId())
                || isBlank(response.parsedMarkdown())
                || response.warnings() == null) {
            throw new AiClientException(
                    AiClientFailureType.INVALID_RESPONSE,
                    200,
                    null,
                    null,
                    List.<FieldErrorResponse>of(),
                    null
            );
        }
        return response;
    }

    /**
     * 일정 추출 응답 검증입니다. 시각이 잘못된 일정 한 건 때문에 파일 전체를 버리지 않고 그 한 건만 뺀다.
     * 다만 추출된 일정이 <b>모두</b> 쓸 수 없으면 「일정 없음」으로 속이지 않고 잘못된 응답으로 본다.
     */
    private ScheduleExtractionResponse validateResponse(ScheduleExtractionResponse response) {
        if (response == null
                || isBlank(response.status())
                || response.schedules() == null
                || response.warnings() == null) {
            throw invalidResponse();
        }
        List<ScheduleExtractionResponse.ExtractedSchedule> usable = response.schedules().stream()
                .filter(schedule -> !isInvalid(schedule))
                .toList();
        if (usable.isEmpty() && !response.schedules().isEmpty()) {
            throw invalidResponse();
        }
        warnDropped("일정", response.schedules().size(), usable.size());
        return new ScheduleExtractionResponse(
                response.status(),
                usable,
                List.copyOf(response.warnings())
        );
    }

    /**
     * 추출된 일정 하나가 일정으로 저장할 수 있는 형태인지 확인합니다.
     * 시각은 파싱 가능한지, 기간이 뒤집히지 않았는지까지 여기서 걸러 서비스로 넘긴다.
     * 제목·공개 범위·순서는 보지 않는다 — 공개 범위는 업로드 요청 값을 쓰고, 빈 제목은 서비스가 채운다.
     */
    private boolean isInvalid(ScheduleExtractionResponse.ExtractedSchedule schedule) {
        if (schedule == null
                || isBlank(schedule.startAt())
                || isBlank(schedule.endAt())) {
            return true;
        }
        try {
            return schedule.endAtInstant().isBefore(schedule.startAtInstant());
        } catch (java.time.format.DateTimeParseException exception) {
            return true;
        }
    }

    /** 쓸 수 없어 뺀 것이 있으면 남긴다. 화면에는 나가지 않으므로 몇 건을 뺐는지는 여기서만 알 수 있다. */
    private static void warnDropped(String what, int received, int usable) {
        if (usable < received) {
            log.warn("AI 가 보낸 {} {}건 가운데 쓸 수 없는 {}건을 뺐습니다.", what, received, received - usable);
        }
    }

    private AiClientException invalidResponse() {
        return new AiClientException(
                AiClientFailureType.INVALID_RESPONSE,
                200,
                null,
                null,
                List.<FieldErrorResponse>of(),
                null
        );
    }

    private WikiTransformationResponse validateResponse(WikiTransformationResponse response) {
        if (response == null
                || isBlank(response.summary())
                || hasInvalidChanges(
                        response.categoryChanges(),
                        response.wikiChanges(),
                        response.relationChanges(),
                        response.indexEntries())) {
            throw invalidResponse();
        }
        return new WikiTransformationResponse(
                response.summary(),
                List.copyOf(response.categoryChanges()),
                List.copyOf(response.wikiChanges()),
                List.copyOf(response.relationChanges()),
                usableIndexEntries(response.indexEntries())
        );
    }

    private WikiEditResponse validateResponse(WikiEditResponse response) {
        if (response == null
                || isBlank(response.agentMessage())
                || hasInvalidChanges(
                        response.categoryChanges(),
                        response.wikiChanges(),
                        response.relationChanges(),
                        response.indexEntries())) {
            throw invalidResponse();
        }
        return new WikiEditResponse(
                response.agentMessage(),
                List.copyOf(response.categoryChanges()),
                List.copyOf(response.wikiChanges()),
                List.copyOf(response.relationChanges()),
                usableIndexEntries(response.indexEntries())
        );
    }

    /**
     * Wiki 변환·수정 응답이 공유하는 변경 목록 검증입니다.
     * 목록 자체가 없거나 각 변경에 action이 없으면 잘못된 응답으로 본다. 목차 항목은 {@link #usableIndexEntries}가 거른다.
     */
    private boolean hasInvalidChanges(
            List<WikiTransformationResponse.CategoryChange> categoryChanges,
            List<WikiTransformationResponse.WikiChange> wikiChanges,
            List<WikiTransformationResponse.RelationChange> relationChanges,
            List<WikiTransformationResponse.IndexEntry> indexEntries
    ) {
        return categoryChanges == null
                || wikiChanges == null
                || relationChanges == null
                || indexEntries == null
                || categoryChanges.stream().anyMatch(change -> change == null || isBlank(change.action()))
                || wikiChanges.stream().anyMatch(change -> change == null || isBlank(change.action()))
                || relationChanges.stream().anyMatch(change -> change == null || isBlank(change.action()));
    }

    /**
     * 목차 항목은 요약의 제안일 뿐이다(목차 파일은 DB 로 다시 그린다). 순서·제목·요약이 빈 항목 때문에 변환 결과
     * 전체를 버리지 않고, 가리키는 Wiki 가 없어 쓸 수 없는 항목만 뺀다.
     */
    private List<WikiTransformationResponse.IndexEntry> usableIndexEntries(
            List<WikiTransformationResponse.IndexEntry> indexEntries) {
        return indexEntries.stream()
                .filter(entry -> entry != null && !isBlank(entry.wikiRef()))
                .toList();
    }

    private AiClientException transportFailure(RestClientException exception) {
        // 연결하다 늦은 것("Connect timed out")은 요청이 닿지 않은 것이라 연결 실패다. 답을 기다리다 늦은 것과 달리
        // AI 서버에 남은 일이 없어 다시 보내도 된다.
        AiClientFailureType failureType =
                hasCause(exception, SocketTimeoutException.class) && !failedToConnect(exception)
                        ? AiClientFailureType.TIMEOUT
                        : AiClientFailureType.CONNECTION_FAILED;

        return new AiClientException(
                failureType,
                null,
                null,
                null,
                List.<FieldErrorResponse>of(),
                exception
        );
    }

    /**
     * 닿지 못했거나 응답을 읽지 못한 것을 가립니다. 성공 응답이라도 JSON 이 아니거나 잘렸으면 읽을 수 없고, 그대로 새어
     * 나가면 화면에는 우리 서버의 오류(500)로 보인다. 본문을 받다 끊기거나 늦은 것은 닿지 못한 것이다.
     */
    private AiClientException callFailure(RestClientException exception) {
        if (exception instanceof ResourceAccessException || hasCause(exception, IOException.class)) {
            return transportFailure(exception);
        }
        return new AiClientException(
                AiClientFailureType.INVALID_RESPONSE, 200, null, null, List.<FieldErrorResponse>of(), exception);
    }

    private static boolean failedToConnect(Throwable throwable) {
        for (Throwable current = throwable; current != null; current = current.getCause()) {
            if (current instanceof SocketTimeoutException timeout) {
                return timeout.getMessage() != null && timeout.getMessage().startsWith("Connect");
            }
        }
        return false;
    }

    private boolean hasCause(Throwable throwable, Class<? extends Throwable> causeType) {
        Throwable current = throwable;
        while (current != null) {
            if (causeType.isInstance(current)) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
