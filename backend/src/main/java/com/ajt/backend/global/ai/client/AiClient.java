package com.ajt.backend.global.ai.client;

import java.time.Duration;

public interface AiClient {

    /**
     * 위키 변환·수정 한 번을 기다리는 최대 시간입니다. 위키 열람 허가도 이만큼만 열어 둔다.
     *
     * <p>AI 서버가 스스로 멈추는 시간보다 길어야 한다. 앞 작업을 최대 10분 기다리고 문서 크기에 따라 최대 30분 일한다
     * ({@code ai/src/agent_runtime/limits.py}). 이보다 먼저 끊으면 AI 서버는 버려질 일을 계속하고, 큰 문서는 늘 실패한다.
     */
    Duration WIKI_TIME_LIMIT = Duration.ofMinutes(45);

    SourceParseResponse parseSource(SourceParseRequest request);

    ScheduleExtractionResponse extractSchedules(ScheduleExtractionRequest request);

    WikiTransformationResponse transformWiki(WikiTransformationRequest request);

    WikiEditResponse editWiki(WikiEditRequest request);

    AnswerGenerationResponse generateAnswer(AnswerGenerationRequest request);
}
