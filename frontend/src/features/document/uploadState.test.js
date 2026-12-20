import { describe, expect, it } from 'vitest'
import { pendingRemovalNoticeOf, uploadStateOf } from './uploadState'

const document = (changes) => ({
  documentCategoryId: '1',
  approvalStatus: 'approved',
  status: 'uploaded',
  rejectionReason: null,
  ...changes,
})

describe('uploadStateOf', () => {
  it('승인 전이면 처리 상태보다 승인 상태를 먼저 알린다', () => {
    expect(uploadStateOf(document({ approvalStatus: 'pending' })).label).toBe('승인 대기')
  })

  it('반려되면 이유를 함께 알린다', () => {
    expect(
      uploadStateOf(document({ approvalStatus: 'rejected', rejectionReason: '작년 규정입니다.' })),
    ).toMatchObject({ label: '반려됨', detail: '작년 규정입니다.' })
  })

  it('승인된 뒤에는 AI 작업 상태를 알린다', () => {
    expect(uploadStateOf(document({})).label).toBe('AI 작업 대기')
    expect(uploadStateOf(document({ status: 'completed' })).label).toBe('위키에 반영됨')
  })

  it('AI 작업이 실패하면 누가 무엇을 할 수 있는지 알린다', () => {
    expect(uploadStateOf(document({ status: 'failed' })).detail).toContain('공간 관리자가')
  })

  it('옮기기 전 공간의 위키에서 빼지 못했으면 반영 상태보다 먼저 알린다', () => {
    expect(
      uploadStateOf(
        document({
          status: 'completed',
          removalPending: true,
          pendingRemovalScopeKey: 'hr',
          pendingRemovalSpaceName: '인사팀',
        }),
      ),
    ).toMatchObject({ label: '옛 공간 정리 못 함', tone: 'danger', detail: expect.stringContaining('「인사팀」') })
  })

  it('볼 수 없는 옛 공간은 이름을 대지 않고 누가 정리할 수 있는지만 알린다', () => {
    const state = uploadStateOf(document({ status: 'completed', removalPending: true }))

    expect(state).toMatchObject({ label: '옛 공간 정리를 기다리는 중', tone: 'info' })
    expect(state.detail).toContain('그 공간의 관리자나 최고관리자가')
  })

  it('공간을 정하지 않은 자료는 승인을 기다리는 것이 아니다', () => {
    expect(uploadStateOf(document({ documentCategoryId: null, approvalStatus: 'pending' })).label).toBe(
      '공간 미지정',
    )
  })
})

describe('pendingRemovalNoticeOf', () => {
  const manages = (scopeKey) => scopeKey === 'hr'

  it('옛 공간에서 뺄 것이 없으면 알리지 않는다', () => {
    expect(pendingRemovalNoticeOf(document({}), manages)).toBeNull()
  })

  it('옛 공간을 관리하는 사람에게만 다시 시도를 보인다', () => {
    expect(
      pendingRemovalNoticeOf(
        document({ removalPending: true, pendingRemovalScopeKey: 'hr', pendingRemovalSpaceName: '인사팀' }),
        manages,
      ),
    ).toMatchObject({ message: expect.stringContaining('「인사팀」'), canRetry: true })
    expect(
      pendingRemovalNoticeOf(
        document({ removalPending: true, pendingRemovalScopeKey: 'sales', pendingRemovalSpaceName: '영업팀' }),
        manages,
      ),
    ).toMatchObject({ message: expect.stringContaining('그 공간의 관리자나 최고관리자가'), canRetry: false })
  })

  it('볼 수 없는 옛 공간은 이름을 대지 않는다', () => {
    const notice = pendingRemovalNoticeOf(document({ removalPending: true }), manages)

    expect(notice.canRetry).toBe(false)
    expect(notice.message).toContain('옮기기 전 공간의 위키')
  })
})
