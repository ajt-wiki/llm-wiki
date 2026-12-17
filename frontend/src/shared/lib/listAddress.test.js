import { describe, expect, it } from 'vitest'
import { listAddress, listConditions, nextConditions, rememberAddress } from './listAddress'

describe('목록으로 돌아가는 주소', () => {
  it('마지막으로 보던 조건을 붙여 준다', () => {
    rememberAddress({ pathname: '/admin/inquiries', search: '?tab=pending&page=2' })
    rememberAddress({ pathname: '/admin/inquiries/7', search: '' })
    expect(listAddress('/admin/inquiries')).toBe('/admin/inquiries?tab=pending&page=2')
  })

  it('메뉴로 처음부터 다시 열면 예전 조건은 잊는다', () => {
    rememberAddress({ pathname: '/admin/inquiries', search: '?tab=pending' })
    rememberAddress({ pathname: '/admin/inquiries', search: '' })
    expect(listAddress('/admin/inquiries')).toBe('/admin/inquiries')
  })

  it('들른 적이 없는 목록은 그냥 그 주소다', () => {
    expect(listAddress('/admin/users')).toBe('/admin/users')
  })
})

describe('주소에 적는 목록의 조건', () => {
  const DEFAULTS = { keyword: '', sort: 'recent', page: 1 }

  it('주소에 없는 조건은 처음 값을 쓰고 쪽 번호는 숫자로 읽는다', () => {
    expect(listConditions(new URLSearchParams('sort=old&page=3'), DEFAULTS)).toEqual({ keyword: '', sort: 'old', page: 3 })
  })

  it('쪽 번호가 이상하면 첫 쪽을 본다', () => {
    expect(listConditions(new URLSearchParams('page=abc'), DEFAULTS).page).toBe(1)
    expect(listConditions(new URLSearchParams('page=-2'), DEFAULTS).page).toBe(1)
  })

  it('조건을 바꾸면 첫 쪽으로 돌아가고 처음 값과 같은 것은 주소에 적지 않는다', () => {
    const next = nextConditions(new URLSearchParams('keyword=연차&page=3'), { sort: 'old' }, DEFAULTS)
    expect(Object.fromEntries(next)).toEqual({ keyword: '연차', sort: 'old' })
    expect(nextConditions(next, { sort: 'recent', keyword: '' }, DEFAULTS).toString()).toBe('')
  })

  it('쪽만 넘기면 나머지 조건은 그대로다', () => {
    const next = nextConditions(new URLSearchParams('keyword=연차'), { page: 2 }, DEFAULTS)
    expect(Object.fromEntries(next)).toEqual({ keyword: '연차', page: '2' })
  })
})
