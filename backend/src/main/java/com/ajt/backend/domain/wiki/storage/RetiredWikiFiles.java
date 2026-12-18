package com.ajt.backend.domain.wiki.storage;

import java.util.Collection;

/**
 * 지워도 될지 모르는 Wiki 파일을 맡기는 정리 대기열입니다.
 *
 * <p>맡긴 파일은 그 경로를 읽은 요청이 끝날 시간을 준 뒤, 그때 DB 가 가리키지 않을 때만 지운다. 그래서
 * 커밋될지 모르는 새 파일도, 커밋 뒤 더는 가리키지 않을 옛 파일도 지워질 걱정 없이 맡길 수 있다.
 * 대기열은 파일에 남으므로 서버가 꺼져도 사라지지 않는다.
 */
public interface RetiredWikiFiles {

    void retire(Collection<String> paths);
}
