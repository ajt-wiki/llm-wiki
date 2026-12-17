import { renderToStaticMarkup } from 'react-dom/server'
import ReactMarkdown from 'react-markdown'
import { describe, expect, it } from 'vitest'
import rehypeKeepUnits from './rehypeKeepUnits'

const render = (markdown) => renderToStaticMarkup(<ReactMarkdown rehypePlugins={[rehypeKeepUnits]}>{markdown}</ReactMarkdown>)
const kept = (markdown) => [...render(markdown).matchAll(/<span class="whitespace-nowrap">([^<]*)<\/span>/g)].map((match) => match[1])

describe('rehypeKeepUnits', () => {
  it('금액의 숫자와 단위가 줄에서 갈라지지 않는다', () => {
    expect(kept('하루 식비는 3만 원까지입니다.')).toEqual(['3만 원'])
    expect(kept('1,500 원, 2억 5천만 원')).toEqual(['1,500 원', '2억 5천만 원'])
  })

  it('날짜와 기간도 붙여 둔다', () => {
    expect(kept('12월 31일까지 쓰고, 3 영업일 안에 올립니다.')).toEqual(['12월 31일', '3 영업일'])
    expect(kept('오후 6 시 30 분')).toEqual(['6 시 30 분'])
  })

  it('단위가 아닌 낱말은 묶지 않는다', () => {
    expect(kept('제32조 휴가는 2026 개정판에서 3번 원칙을 봅니다.')).toEqual([])
    expect(kept('회의실 3 일반석')).toEqual([])
  })

  it('글자는 바꾸지 않고, 코드는 건드리지 않는다', () => {
    expect(render('식비 3만 원까지').replace(/<[^>]+>/g, '')).toBe('식비 3만 원까지')
    expect(kept('`3만 원`')).toEqual([])
  })
})
