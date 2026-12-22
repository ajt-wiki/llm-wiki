import { describe, expect, it } from 'vitest'
import { extractHeadings, withoutTitleHeading } from './headings'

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

describe('extractHeadings', () => {
  it('같은 제목이 되풀이되면 뒤엣것에 번호를 붙여 서로 다른 자리로 뛰게 한다', () => {
    const headings = extractHeadings('## 연차\n### 예외\n## 병가\n### 예외\n### 예외 2')
    expect(headings.map((heading) => heading.label)).toEqual(['연차', '예외', '병가', '예외', '예외 2'])
    expect(new Set(headings.map((heading) => heading.id)).size).toBe(5)
  })
})
