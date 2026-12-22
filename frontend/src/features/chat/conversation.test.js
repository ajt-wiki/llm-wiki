import { describe, expect, it } from 'vitest'
import { isConversationGone } from './conversation'

describe('지난 대화를 불러오지 못했을 때', () => {
  it('서버가 없는 대화라고 하면 버린다', () => {
    expect([400, 404].map((status) => isConversationGone({ status }))).toEqual([true, true])
  })

  it('잠깐 끊기거나 서버가 바쁘면 대화를 버리지 않는다', () => {
    expect([0, 401, 500, 503, 504].map((status) => isConversationGone({ status }))).toEqual(Array(5).fill(false))
    expect(isConversationGone(undefined)).toBe(false)
  })
})
