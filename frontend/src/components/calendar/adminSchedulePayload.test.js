import { describe, expect, it } from 'vitest'
import { adminSchedulePayload } from './adminSchedulePayload'

const values = {
  title: '워크숍',
  content: '',
  location: '',
  visibilityType: 'space',
  scopeKeys: ['S_hr'],
  startAt: '2026-12-24T09:00',
  endAt: '2026-12-24T18:00',
}

describe('관리자 일정 저장 내용', () => {
  it('화면에서 고치지 않는 「대상」은 읽어 온 그대로 보낸다', () => {
    expect(adminSchedulePayload(values, { targetText: '신입사원' }).targetText).toBe('신입사원')
  })

  it('새 일정은 대상을 비워 보낸다', () => {
    expect(adminSchedulePayload(values, null)).toMatchObject({
      title: '워크숍', content: null, location: null, targetText: null, scopeKeys: ['S_hr'],
    })
  })

  it('전체 공개면 공간을 보내지 않는다', () => {
    expect(adminSchedulePayload({ ...values, visibilityType: 'all' }, null).scopeKeys).toEqual([])
  })
})
