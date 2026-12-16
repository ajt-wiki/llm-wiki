import { describe, expect, it } from 'vitest'
import { memberActionsFor } from './memberActions'

const manager = { userId: '1', role: 'manager' }
const otherManager = { userId: '2', role: 'manager' }
const member = { userId: '3', role: 'member' }

describe('memberActionsFor', () => {
  it('공간 관리자는 구성원만 뺄 수 있고 관리자를 정하지 못한다', () => {
    const viewer = { userId: '1', isSuperAdmin: false, isManager: true }

    expect(memberActionsFor(member, viewer)).toEqual({ canChangeRole: false, canLeave: false, canRemove: true })
    expect(memberActionsFor(otherManager, viewer).canRemove).toBe(false)
    expect(memberActionsFor(manager, viewer)).toEqual({ canChangeRole: false, canLeave: true, canRemove: false })
  })

  it('구성원은 스스로 나가는 것만 할 수 있다', () => {
    const viewer = { userId: '3', isSuperAdmin: false, isManager: false }

    expect(memberActionsFor(member, viewer)).toEqual({ canChangeRole: false, canLeave: true, canRemove: false })
    expect(memberActionsFor(manager, viewer).canRemove).toBe(false)
  })

  it('최고관리자는 들어가 있지 않아도 관리자를 정하고 뺄 수 있다', () => {
    const viewer = { userId: '9', isSuperAdmin: true, isManager: false }

    expect(memberActionsFor(manager, viewer)).toEqual({ canChangeRole: true, canLeave: false, canRemove: true })
  })
})
