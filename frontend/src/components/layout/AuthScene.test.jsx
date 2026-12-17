import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import AuthScene from './AuthScene'

const html = renderToStaticMarkup(<AuthScene />)
const numbersOf = (name) => [...html.matchAll(new RegExp(`data-${name}="(\\d+)"`, 'g'))].map((match) => match[1])

describe('AuthScene', () => {
  it('그림 속 문장은 모두 근거 문서 목록에 있는 파일에서 나온다', () => {
    const files = numbersOf('source')
    const cited = numbersOf('cites')
    expect(cited.length).toBeGreaterThan(0)
    expect(cited.every((number) => files.includes(number))).toBe(true)
    expect(files.every((number) => cited.includes(number))).toBe(true)
  })

  it('장식이라 화면 낭독기는 건너뛴다', () => {
    expect(html).toMatch(/^<div[^>]*aria-hidden="true"/)
  })
})
