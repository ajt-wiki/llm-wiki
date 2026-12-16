package com.ajt.backend.domain.document.service;

/**
 * 임대가 끝난 사이 다른 작업자가 이어받은 작업을 옛 작업자가 바꾸려 할 때 던집니다.
 *
 * <p>오래 멈췄다가 깨어난 작업자는 자기가 아직 주인이라고 믿는다. 이 예외가 트랜잭션을 되돌려 같은 문서가
 * 위키에 두 번 반영되지 않게 한다.
 */
public class AiJobTakenOverException extends RuntimeException {

    public AiJobTakenOverException(long jobId) {
        super("다른 작업자가 이어받은 AI 작업입니다: " + jobId);
    }
}
