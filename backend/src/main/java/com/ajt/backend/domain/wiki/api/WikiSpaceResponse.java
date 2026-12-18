package com.ajt.backend.domain.wiki.api;

/**
 * 볼 수 있는 공간 한 건입니다({@code GET /api/v1/wiki-spaces}).
 *
 * @param canManage 이 공간의 자료를 고칠 수 있는지. 화면이 올리기·채팅 수정 버튼을 보일지 정한다
 */
public record WikiSpaceResponse(
        String scopeKey,
        String name,
        boolean canManage,
        long wikiCount
) {
}
