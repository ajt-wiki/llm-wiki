import { describe, expect, it } from 'vitest'
import { ALL_SCOPE_KEY } from '@/shared/constants/enums'
import { spaceColor } from './spaceColor'

describe('spaceColor', () => {
  it('같은 공간은 어느 화면에서나 같은 색이다', () => {
    expect(spaceColor('S-hr')).toBe(spaceColor('S-hr'))
  })

  it('전체 공개 공간의 색은 다른 공간이 쓰지 않는다', () => {
    const others = Array.from({ length: 200 }, (_, index) => spaceColor(`S-${index}`))
    expect(others).not.toContain(spaceColor(ALL_SCOPE_KEY))
  })

  it('공간마다 색이 한쪽으로 몰리지 않는다', () => {
    const others = Array.from({ length: 200 }, (_, index) => spaceColor(`S-${index}`))
    expect(new Set(others).size).toBeGreaterThan(4)
  })
})
