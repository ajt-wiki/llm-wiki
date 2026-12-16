import { describe, expect, it } from 'vitest'
import { withoutTitleHeading } from './headings'

describe('withoutTitleHeading', () => {
  it('화면이 이미 보여 준 제목과 같은 첫 줄 제목은 뺀다', () => {
    expect(withoutTitleHeading('# 휴가 규정\n\n연차는 15일입니다.', '휴가 규정')).toBe('연차는 15일입니다.')
  })

  it('맨 앞에 설정 블록이 있어도 제목을 찾아 뺀다', () => {
    const source = '---\ntitle: 휴가 규정\n---\n\n# 휴가 규정\n본문'
    expect(withoutTitleHeading(source, '휴가 규정')).toBe('본문')
  })

  it('제목과 다른 첫 줄은 남긴다', () => {
    expect(withoutTitleHeading('# 연차\n본문', '휴가 규정')).toBe('# 연차\n본문')
    expect(withoutTitleHeading('본문', '휴가 규정')).toBe('본문')
  })
})
