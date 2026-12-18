import { describe, expect, it } from 'vitest'
import { canManageSchedule, filterBySpaceTab, publishableSpaces } from './scheduleSpaces'

const events = [
  { id: '1', visibilityType: 'all', scopeKeys: [] },
  { id: '2', visibilityType: 'space', scopeKeys: ['S1'] },
  { id: '3', visibilityType: 'space', scopeKeys: ['S2'] },
  { id: '4', visibilityType: 'space', scopeKeys: ['S1', 'S2'] },
  { id: '5', visibilityType: 'personal', scopeKeys: [] },
]

describe('filterBySpaceTab', () => {
  it('전체 탭이면 모두 남긴다', () => {
    expect(filterBySpaceTab(events, null)).toHaveLength(5)
  })

  it('공간을 고르면 전체 공개와 그 공간의 일정만 남긴다', () => {
    expect(filterBySpaceTab(events, 'S1').map((event) => event.id)).toEqual(['1', '2', '4'])
  })
})

describe('canManageSchedule', () => {
  const manages = (...keys) => ({ isSuperAdmin: false, canManageSpace: (key) => keys.includes(key) })

  it('함께 공개한 공간 중 하나라도 관리하면 고칠 수 있다', () => {
    expect(events.filter((event) => canManageSchedule(event, manages('S1'))).map((event) => event.id)).toEqual(['2', '4'])
  })

  it('전체 공개 일정은 최고관리자만 고친다', () => {
    expect(canManageSchedule(events[0], { isSuperAdmin: true, canManageSpace: () => false })).toBe(true)
    expect(canManageSchedule(events[0], manages('S1'))).toBe(false)
  })
})

describe('publishableSpaces', () => {
  const spaces = [
    { scopeKey: 'ALL', name: '전체 공개', canManage: true },
    { scopeKey: 'S1', name: '영업', canManage: true },
    { scopeKey: 'S2', name: '인사', canManage: false },
  ]

  it('관리하는 공간만 고를 수 있고, 전체 공개는 따로 고른다', () => {
    expect(publishableSpaces(spaces).map((space) => space.scopeKey)).toEqual(['S1'])
  })

  it('이미 공개 중인 공간은 관리하지 않아도 남겨 둔다', () => {
    expect(publishableSpaces(spaces, ['S1', 'S2', 'S9']).map((space) => space.name)).toEqual([
      '영업',
      '인사',
      '볼 수 없는 공간',
    ])
  })
})
