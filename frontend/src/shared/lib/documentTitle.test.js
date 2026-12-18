import { describe, expect, it } from 'vitest'
import { documentTitle } from './documentTitle'

describe('브라우저 탭 제목', () => {
  it('여러 탭을 열어도 구분되게 화면 이름을 앞에 적는다', () => {
    expect(documentTitle('휴가 규정')).toBe('휴가 규정 - AJT')
  })

  it('화면 이름이 없으면 서비스 이름만 적는다', () => {
    expect(documentTitle(undefined)).toBe('AJT')
    expect(documentTitle('AJT')).toBe('AJT')
  })
})
