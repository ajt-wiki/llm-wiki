package com.ajt.backend.global.page;

import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

/** 목록 API가 받은 page(1부터)와 size를 확인해 조회에 쓸 값으로 바꿉니다. */
public final class PageRequests {

    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 100;

    private PageRequests() {
    }

    /** @param invalid 값이 잘못됐을 때 돌려줄 오류 코드. API마다 계약이 정한 코드가 다르다. */
    public static PageRequest of(Integer page, Integer size, Sort sort, ErrorCode invalid) {
        int safePage = page == null ? 1 : page;
        int safeSize = size == null ? DEFAULT_SIZE : size;
        if (safePage < 1) {
            throw new BusinessException(invalid, "page는 1 이상이어야 합니다.");
        }
        if (safeSize < 1 || safeSize > MAX_SIZE) {
            throw new BusinessException(invalid, "size는 1 이상 100 이하여야 합니다.");
        }
        // 건너뛸 줄 수가 int를 넘으면 JPA가 조회하다 예외를 내 500이 된다.
        if ((safePage - 1L) * safeSize > Integer.MAX_VALUE) {
            throw new BusinessException(invalid, "page가 너무 큽니다.");
        }
        return PageRequest.of(safePage - 1, safeSize, sort);
    }
}
