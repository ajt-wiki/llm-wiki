import { describe, it, expect } from 'vitest'
import {
  INQUIRY_INBOX_FILTERS,
  INQUIRY_STATUS_FILTER,
  INQUIRY_STATUS_FILTERS,
  toInquiryStatusParam,
} from './statusFilter'

describe('문의 목록 상태 필터(S15P11B106-226)', () => {
  it('탭은 모두, 답변 대기, 답변 완료 순서다', () => {
    expect(INQUIRY_STATUS_FILTERS).toEqual([
      { value: 'all', label: '모두' },
      { value: 'pending', label: '답변 대기' },
      { value: 'done', label: '답변 완료' },
    ])
  })

  it('담당 문의는 답할 것부터 보이게 답변 대기, 답변 완료, 모두 순서다', () => {
    expect(INQUIRY_INBOX_FILTERS.map(({ label }) => label)).toEqual(['답변 대기', '답변 완료', '모두'])
  })

  it("'전체' 선택은 status 파라미터를 보내지 않는다(권한 범위 전체 조회)", () => {
    expect(toInquiryStatusParam(INQUIRY_STATUS_FILTER.ALL)).toBeUndefined()
    expect(toInquiryStatusParam('')).toBeUndefined()
    expect(toInquiryStatusParam(undefined)).toBeUndefined()
  })

  it('답변 대기와 답변 완료 탭은 백엔드 status 값(pending/done)으로 필터링한다', () => {
    expect(toInquiryStatusParam(INQUIRY_STATUS_FILTER.PENDING)).toBe('pending')
    expect(toInquiryStatusParam(INQUIRY_STATUS_FILTER.DONE)).toBe('done')
  })
})
