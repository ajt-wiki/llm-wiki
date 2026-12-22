import { describe, expect, it } from 'vitest'
import { createQueryClient } from './queryClient'

describe('조회 다시 하기', () => {
  const retry = createQueryClient().getDefaultOptions().queries.retry

  it('일시 오류는 한 번 다시 묻는다', () => {
    expect(retry(0, { status: 503 })).toBe(true)
    expect(retry(1, { status: 503 })).toBe(false)
  })

  it('로그인이 끝난 401 은 다시 묻지 않고 바로 로그아웃으로 넘어간다', () => {
    // 켜 둔 창에서 메뉴 숫자를 저절로 묻다가 로그인이 끝나면 조회마다 401 을 두 번씩 받지 않는다.
    expect(retry(0, { status: 401 })).toBe(false)
  })
})
