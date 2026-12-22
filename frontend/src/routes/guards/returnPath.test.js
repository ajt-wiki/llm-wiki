import { describe, expect, it } from 'vitest'
import { returnPathOf } from './returnPath'

describe('로그인한 뒤 돌아갈 곳', () => {
  it('찾던 말과 보던 자리까지 되돌린다', () => {
    expect(returnPathOf({ pathname: '/search', search: '?q=연차', hash: '' })).toBe('/search?q=연차')
    expect(returnPathOf({ pathname: '/wiki/3', search: '', hash: '#wiki-h-예외' })).toBe('/wiki/3#wiki-h-예외')
  })

  it('가려던 곳이 없으면 홈으로 간다', () => {
    expect(returnPathOf(undefined)).toBe('/')
  })
})
