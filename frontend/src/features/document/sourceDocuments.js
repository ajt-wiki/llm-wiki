import { DOCUMENT_APPROVAL } from '@/shared/constants/enums'

/**
 * 원본 문서 화면이 보여 주는 자료의 기준. 목록·왼쪽 개수·탭 숫자가 모두 이것을 쓴다 — 따로 적어
 * 두면 탭은 13, 목록은 9처럼 어긋난다(S15P11B106-300).
 *
 * 공간을 정했고 승인된 자료는 모두 보여 준다. 예전에는 위키에 반영이 끝난 것만 보여 줘서,
 * AI가 읽는 중이거나 읽지 못한 자료는 관리자가 찾을 곳이 없었다. 지금은 상태 열로 구분한다.
 */
export const SOURCE_DOCUMENTS = { classified: true, approvalStatus: DOCUMENT_APPROVAL.APPROVED }
