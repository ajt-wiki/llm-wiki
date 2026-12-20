import { describe, expect, it } from 'vitest'
import { deleteErrorMessage } from './deleteErrorMessage'

describe('자료를 지우지 못했을 때 알림', () => {
  it('AI 작업 중이라 못 지우면 서버가 알려 준 이유를 그대로 보여 준다', () => {
    const error = { status: 409, code: 'DOCUMENT_ALREADY_IN_JOB', message: 'AI 작업을 기다리는 자료입니다.' }
    expect(deleteErrorMessage(error)).toBe('AI 작업을 기다리는 자료입니다.')
  })

  it('권한이 없거나 알 수 없는 오류면 짧게 알린다', () => {
    expect(deleteErrorMessage({ status: 403, message: 'Forbidden' })).toBe('이 자료를 지울 권한이 없습니다.')
    expect(deleteErrorMessage({ status: 500, message: 'Internal' })).toBe('자료를 지우지 못했습니다.')
    expect(deleteErrorMessage(undefined)).toBe('자료를 지우지 못했습니다.')
  })
})
