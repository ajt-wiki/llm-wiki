import { describe, expect, it } from 'vitest'
import { chooseSpace } from './wikiSpaceChoice'

const space = (scopeKey, wikiCount) => ({ scopeKey, name: scopeKey, wikiCount })

describe('위키 화면을 열 때 고를 공간', () => {
  const spaces = [space('ALL', 0), space('S-hr', 4), space('S-dev', 2)]

  it('지난번에 보던 공간을 연다', () => {
    expect(chooseSpace(spaces, 'S-dev')).toBe('S-dev')
  })

  it('보던 공간이 없으면 위키가 있는 첫 공간을 연다 — 빈 첫 공간이 아니라', () => {
    expect(chooseSpace(spaces, null)).toBe('S-hr')
  })

  it('보던 공간이 비었거나 이제 볼 수 없으면 위키가 있는 공간으로 간다', () => {
    expect(chooseSpace(spaces, 'ALL')).toBe('S-hr')
    expect(chooseSpace(spaces, 'S-gone')).toBe('S-hr')
  })

  it('어느 공간에도 위키가 없으면 보던 공간, 그것도 없으면 첫 공간을 연다', () => {
    const empty = [space('ALL', 0), space('S-hr', 0)]
    expect(chooseSpace(empty, 'S-hr')).toBe('S-hr')
    expect(chooseSpace(empty, null)).toBe('ALL')
  })

  it('공간 목록을 받기 전에는 고르지 않는다', () => {
    expect(chooseSpace([], 'S-hr')).toBe('')
  })
})
