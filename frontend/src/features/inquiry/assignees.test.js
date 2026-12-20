import { describe, expect, it } from 'vitest'
import { assigneeLabel, managerOf } from './assignees'

const KIM = {
  assigneeId: '7',
  name: '김관리',
  department: { departmentId: '2', name: '인사팀' },
  superAdmin: false,
  managedSpaces: [
    { scopeKey: 'S1', name: '인사 규정' },
    { scopeKey: 'S2', name: '복지' },
  ],
}
const PARK = {
  assigneeId: '1',
  name: '박대표',
  department: { departmentId: '1', name: '경영지원' },
  superAdmin: true,
  managedSpaces: [{ scopeKey: 'ALL', name: '전체 공개' }],
}
const LEE = { assigneeId: '9', name: '이관리', department: null, superAdmin: false, managedSpaces: [] }

describe('문의 담당자 고르기', () => {
  it('누가 무엇을 맡는지 알 수 있게 관리하는 공간을 이름 옆에 적는다', () => {
    expect(assigneeLabel(KIM)).toBe('김관리 (인사팀) · 인사 규정, 복지 관리')
  })

  it('최고관리자는 전체 공개 공간 대신 최고관리자라고 적는다', () => {
    expect(assigneeLabel(PARK)).toBe('박대표 (경영지원) · 최고관리자')
    expect(assigneeLabel({ ...PARK, managedSpaces: [...PARK.managedSpaces, { scopeKey: 'S1', name: '인사 규정' }] }))
      .toBe('박대표 (경영지원) · 최고관리자, 인사 규정 관리')
  })

  it('알려 줄 공간이 없으면 이름과 부서만 적는다', () => {
    expect(assigneeLabel(LEE)).toBe('이관리')
  })

  it('위키 공간의 관리자를 찾는다. 전체 공개 위키는 최고관리자가 맡는다', () => {
    const candidates = [KIM, LEE, PARK]
    expect(managerOf(candidates, 'S2')).toBe('7')
    expect(managerOf(candidates, 'ALL')).toBe('1')
    expect(managerOf(candidates, 'S9')).toBe('')
    expect(managerOf(candidates, undefined)).toBe('')
  })
})
