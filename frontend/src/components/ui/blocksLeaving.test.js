import { describe, expect, it } from 'vitest'
import { blocksLeaving } from './blocksLeaving'

const at = (pathname, state = null) => ({ pathname, state })

describe('쓰던 글을 두고 나가기', () => {
  it('쓰던 글이 있으면 다른 화면으로 가기 전에 묻는다', () => {
    expect(blocksLeaving({ dirty: true, current: at('/inquiries/new'), next: at('/') })).toBe(true)
  })

  it('쓴 것이 없으면 묻지 않는다', () => {
    expect(blocksLeaving({ dirty: false, current: at('/inquiries/new'), next: at('/') })).toBe(false)
  })

  it('보낸 뒤에 넘어갈 때는 묻지 않는다', () => {
    expect(blocksLeaving({ dirty: true, current: at('/inquiries/new'), next: at('/inquiries', { saved: true }) })).toBe(false)
  })

  it('로그인이 끝나 로그인 화면으로 갈 때는 막지 않는다', () => {
    expect(blocksLeaving({ dirty: true, current: at('/inquiries/new'), next: at('/login') })).toBe(false)
  })
})
