package com.ajt.backend.domain.question;

import java.util.Locale;

/** 답변 출처의 종류입니다. 질문 유형({@link QuestionType})과 달리 출처 하나는 둘 중 하나다. */
public enum AnswerSourceType {
    WIKI,
    SCHEDULE;

    public String apiValue() {
        return name().toLowerCase(Locale.ROOT);
    }
}
