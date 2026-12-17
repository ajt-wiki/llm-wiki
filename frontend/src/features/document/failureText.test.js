import { describe, expect, it } from 'vitest'
import { failureDetail, failureText } from './failureText'

describe('failureText', () => {
  it('서버가 코드만 보내면 무슨 일인지와 할 일을 우리말로 적는다', () => {
    for (const code of ['BAD_REQUEST', 'UNAUTHORIZED', 'SERVER_ERROR', 'UNEXPECTED_STATUS', 'CONNECTION_FAILED', 'TIMEOUT', 'INVALID_RESPONSE']) {
      expect(failureText(code)).not.toMatch(/[A-Z]{3}/)
    }
    expect(failureText('CONNECTION_FAILED')).toContain('AI와 연결되지 않아')
  })

  it('이미 글로 적힌 이유는 그대로 둔다', () => {
    expect(failureText('글자를 찾지 못했습니다.')).toBe('글자를 찾지 못했습니다.')
  })

  it('이유가 없으면 없다고 적는다', () => {
    expect(failureText(null)).toBe('왜 멈췄는지 기록이 없습니다.')
  })
})

describe('AI 서버가 글 뒤에 붙여 보내는 개발용 원문', () => {
  const reason =
    "에이전트 실행에 실패했습니다 — AI 처리 중 예상하지 못한 오류가 발생했습니다. 다시 시도해 보시고, 반복되면 개발팀에 알려 주세요. (TypeError, 마지막 도달 단계: search: 'list' object (x) is not callable)"

  it('읽는 사람에게 할 말만 남긴다', () => {
    expect(failureText(reason)).toBe(
      'AI 처리 중 예상하지 못한 오류가 발생했습니다. 다시 시도해 보시고, 반복되면 개발팀에 알려 주세요.',
    )
  })

  it('원문은 버리지 않고 따로 준다', () => {
    expect(failureDetail(reason)).toBe("TypeError, 마지막 도달 단계: search: 'list' object (x) is not callable")
  })

  it('너무 길어 끝이 잘린 글에서도 나눈다', () => {
    expect(failureText(reason.slice(0, -10))).not.toContain('TypeError')
  })

  it('보통 괄호는 그대로 둔다', () => {
    expect(failureText('파일을 열 수 없습니다(암호가 걸림)')).toBe('파일을 열 수 없습니다(암호가 걸림)')
    expect(failureDetail('파일을 열 수 없습니다(암호가 걸림)')).toBeNull()
    expect(failureDetail(null)).toBeNull()
  })
})
