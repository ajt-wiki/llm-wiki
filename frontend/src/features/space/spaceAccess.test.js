import { describe, expect, it } from 'vitest'
import { spaceAccessOf } from './spaceAccess'

const superAdmin = { role: 'super_admin', spaces: [{ scopeKey: 'S1', role: 'member' }] }
const manager = {
  role: 'member',
  spaces: [
    { scopeKey: 'S1', role: 'manager' },
    { scopeKey: 'S2', role: 'member' },
  ],
}

describe('spaceAccessOf', () => {
  it('공간 관리자는 관리하는 공간만 고친다', () => {
    const access = spaceAccessOf(manager)
    expect(access.managesAnySpace).toBe(true)
    expect(access.canManageSpace('S1')).toBe(true)
    expect(access.canManageSpace('S2')).toBe(false)
    expect(access.canManageSpace('S3')).toBe(false)
  })

  it('전체 공개는 최고관리자만 고친다', () => {
    expect(spaceAccessOf(superAdmin).canManageSpace('ALL')).toBe(true)
    expect(spaceAccessOf(manager).canManageSpace('ALL')).toBe(false)
  })

  it('최고관리자라도 구성원으로만 들어간 공간은 고치지 못한다', () => {
    const access = spaceAccessOf(superAdmin)
    expect(access.isSuperAdmin).toBe(true)
    expect(access.canManageSpace('S1')).toBe(false)
  })

  it('구성원이거나 로그인하지 않았으면 관리하는 공간이 없다', () => {
    expect(spaceAccessOf({ role: 'member', spaces: [{ scopeKey: 'S1', role: 'member' }] }).managesAnySpace).toBe(false)
    expect(spaceAccessOf(null)).toMatchObject({ isSuperAdmin: false, managesAnySpace: false })
  })
})
