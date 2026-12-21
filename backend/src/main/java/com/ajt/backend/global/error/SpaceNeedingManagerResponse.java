package com.ajt.backend.global.error;

/**
 * 승인을 기다리는 자료가 있는데 하려던 일로 승인할 관리자가 남지 않게 되는 공간입니다. 이 공간에 다른 관리자를
 * 정하면 막힌 일을 다시 할 수 있다.
 *
 * @param pendingCount 이 공간에서 승인을 기다리는 자료 수
 */
public record SpaceNeedingManagerResponse(String scopeKey, String name, long pendingCount) {
}
