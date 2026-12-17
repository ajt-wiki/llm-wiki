import { describe, expect, it } from 'vitest'
import { failureText } from './failureText'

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
