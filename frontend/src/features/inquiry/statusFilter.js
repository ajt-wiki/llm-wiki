import { INQUIRY_STATUS, INQUIRY_STATUS_LABELS } from '@/shared/constants/enums'

// 문의 목록 위쪽의 탭(S15P11B106-226). 백엔드 `GET /api/v1/inquiries` 의 status(pending|done)를 그대로 쓴다.
export const INQUIRY_STATUS_FILTER = Object.freeze({
  ALL: 'all',
  PENDING: INQUIRY_STATUS.PENDING,
  DONE: INQUIRY_STATUS.DONE,
})

export const INQUIRY_STATUS_FILTERS = Object.freeze([
  { value: INQUIRY_STATUS_FILTER.ALL, label: '모두' },
  { value: INQUIRY_STATUS_FILTER.PENDING, label: INQUIRY_STATUS_LABELS[INQUIRY_STATUS.PENDING] },
  { value: INQUIRY_STATUS_FILTER.DONE, label: INQUIRY_STATUS_LABELS[INQUIRY_STATUS.DONE] },
])

// 담당 문의는 할 일 목록이라 답할 것부터 연다. 내가 보낸 문의는 온 답변을 보러 오므로 「모두」부터 연다.
export const INQUIRY_INBOX_FILTERS = Object.freeze([...INQUIRY_STATUS_FILTERS.slice(1), INQUIRY_STATUS_FILTERS[0]])

// 목록 API로 보낼 status. 「모두」는 undefined로 두어 상태를 가리지 않고 조회한다.
export function toInquiryStatusParam(filter) {
  return filter === INQUIRY_STATUS_FILTER.PENDING || filter === INQUIRY_STATUS_FILTER.DONE
    ? filter
    : undefined
}
