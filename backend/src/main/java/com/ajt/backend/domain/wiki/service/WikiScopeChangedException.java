package com.ajt.backend.domain.wiki.service;

/**
 * AI 가 위키를 읽은 뒤 반영하기 전에 같은 공간이 바뀌었을 때 던집니다.
 *
 * <p>그대로 반영하면 그 사이의 수정을 덮어쓴다. 호출자는 새 내용으로 다시 요청하거나 실패로 남긴다.
 */
public class WikiScopeChangedException extends IllegalStateException {

    public WikiScopeChangedException() {
        super("Wiki 공간이 변경되었습니다. 변경안을 다시 생성해야 합니다.");
    }
}
