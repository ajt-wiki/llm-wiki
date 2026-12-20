import { DOCUMENT_APPROVAL } from '@/shared/constants/enums'

const PROCESSING_STATES = {
  uploaded: { label: 'AI 작업 대기', tone: 'info' },
  parsing: { label: 'AI가 읽는 중', tone: 'info' },
  processing: { label: 'AI가 읽는 중', tone: 'info' },
  completed: { label: '위키에 반영됨', tone: 'success' },
  failed: { label: 'AI 작업 실패', tone: 'danger', detail: '공간 관리자가 다시 읽게 할 수 있습니다.' },
  cancelled: { label: '작업 중단됨', tone: 'neutral' },
  deleting: { label: '삭제 중', tone: 'warning' },
}

const RETRY_BY_OLD_SPACE_MANAGER = '그 공간의 관리자나 최고관리자가 다시 시도하면 빠집니다.'

/**
 * 올린 사람에게 보여 줄 자료의 상태. 승인 상태가 처리 상태보다 먼저다 —
 * 승인 전 자료의 처리 상태는 늘 uploaded라 그대로 보여 주면 곧 처리될 것처럼 읽힌다.
 *
 * @returns {{label: string, tone: string, detail: string|null}}
 */
export function uploadStateOf(document) {
  if (!document.documentCategoryId) {
    return { label: '공간 미지정', tone: 'neutral', detail: '공간과 카테고리를 정하면 승인을 요청합니다.' }
  }
  if (document.approvalStatus === DOCUMENT_APPROVAL.PENDING) {
    return { label: '승인 대기', tone: 'warning', detail: '공간 관리자가 확인하면 AI가 읽습니다.' }
  }
  if (document.approvalStatus === DOCUMENT_APPROVAL.REJECTED) {
    return { label: '반려됨', tone: 'danger', detail: document.rejectionReason }
  }
  // 옮긴 공간에서는 잘 쓰이고 있어도, 옮기기 전 공간의 위키에 내용이 남아 있으면 그쪽이 먼저다.
  // 볼 수 없는 공간은 서버가 이름을 알려 주지 않는다. 그럴 때는 기다리라고만 알린다.
  if (document.removalPending) {
    return document.pendingRemovalSpaceName
      ? {
          label: '옛 공간 정리 못 함',
          tone: 'danger',
          detail: `옮기기 전 공간 「${document.pendingRemovalSpaceName}」의 위키에 이 자료 내용이 남아 있습니다.`,
        }
      : { label: '옛 공간 정리를 기다리는 중', tone: 'info', detail: RETRY_BY_OLD_SPACE_MANAGER }
  }
  const state = PROCESSING_STATES[document.status] ?? { label: document.status, tone: 'neutral' }
  return { detail: null, ...state }
}

/**
 * 옮기기 전 공간의 위키에서 이 자료를 아직 빼지 못했다는 알림. 다시 시도는 그 공간을 관리하는 사람만 한다.
 *
 * @param {(scopeKey: string) => boolean} canManageSpace
 * @returns {{message: string, canRetry: boolean} | null}
 */
export function pendingRemovalNoticeOf(document, canManageSpace) {
  if (!document.removalPending) {
    return null
  }
  const where = document.pendingRemovalSpaceName
    ? `옮기기 전 공간 「${document.pendingRemovalSpaceName}」의 위키`
    : '옮기기 전 공간의 위키'
  const canRetry = Boolean(document.pendingRemovalScopeKey) && canManageSpace(document.pendingRemovalScopeKey)
  return {
    message: `${where}에서 이 자료 내용을 빼지 못했습니다. ${canRetry ? '다시 시도하면 그 공간에서 뺍니다.' : RETRY_BY_OLD_SPACE_MANAGER}`,
    canRetry,
  }
}
