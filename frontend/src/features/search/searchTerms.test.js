import { describe, expect, it } from 'vitest'
import { isQuestion, markTerms, mergeHits, searchPath, searchTerms } from './searchTerms'

describe('searchTerms', () => {
  it('물어본 문장에서 자료를 찾을 낱말만 남긴다', () => {
    expect(searchTerms('연차는 며칠 전에 신청해야 하나요?')).toEqual(['연차', '신청'])
  })

  it('조사를 떼어 낸다', () => {
    expect(searchTerms('출장비를 법인카드로 정산하는 방법')).toEqual(['출장비', '법인카드', '정산', '방법'])
  })

  it('두 글자 낱말은 조사처럼 끝나도 그대로 둔다', () => {
    expect(searchTerms('휴가 회의 평가')).toEqual(['휴가', '회의', '평가'])
  })

  it('같은 낱말은 한 번만, 네 개까지만 쓴다', () => {
    expect(searchTerms('휴가 휴가는 급여 복지 교육 보안')).toEqual(['휴가', '급여', '복지', '교육'])
  })

  it('남는 낱말이 없으면 적은 글을 그대로 쓴다', () => {
    expect(searchTerms('왜?')).toEqual(['왜'])
    expect(searchTerms('   ')).toEqual([])
  })

  it('파일 이름은 쪼개지 않는다', () => {
    expect(searchTerms('취업규칙_2026개정.pdf')).toEqual(['취업규칙_2026개정.pdf'])
  })
})

describe('isQuestion', () => {
  it('여러 낱말로 적거나 물음표로 끝나면 질문으로 본다', () => {
    expect(isQuestion('연차는 며칠 전에 신청해야 하나요?')).toBe(true)
    expect(isQuestion('연차 신청 방법')).toBe(true)
    expect(isQuestion('연차?')).toBe(true)
  })

  it('낱말 하나면 AI에게 묻지 않고 목록만 찾는다', () => {
    expect(isQuestion('연차')).toBe(false)
    expect(isQuestion(' 취업규칙.pdf ')).toBe(false)
  })
})

describe('mergeHits', () => {
  const item = (id, at) => ({ id, at })

  it('찾은 낱말이 많은 자료를 먼저, 같으면 최근 것을 먼저 보여 준다', () => {
    const hits = mergeHits(
      [[item('a', '2026-12-01'), item('b', '2026-12-10')], [item('c', '2026-12-14'), item('a', '2026-12-01')]],
      { idOf: (hit) => hit.id, timeOf: (hit) => hit.at },
    )
    expect(hits.map((hit) => hit.id)).toEqual(['a', 'c', 'b'])
  })
})

describe('markTerms', () => {
  it('찾은 낱말만 따로 잘라 준다', () => {
    expect(markTerms('연차와 반차 사용 기준', ['연차', '기준'])).toEqual([
      { text: '연차', hit: true },
      { text: '와 반차 사용 ', hit: false },
      { text: '기준', hit: true },
    ])
  })

  it('특수 문자가 든 낱말과 대소문자를 글자 그대로 찾는다', () => {
    expect(markTerms('VPN(사내) 안내', ['vpn('])).toEqual([
      { text: 'VPN(', hit: true },
      { text: '사내) 안내', hit: false },
    ])
  })

  it('낱말이 없으면 통째로 돌려준다', () => {
    expect(markTerms('안내', [])).toEqual([{ text: '안내', hit: false }])
  })
})

describe('searchPath', () => {
  it('물음표나 & 가 든 말도 주소에 안전하게 담는다', () => {
    expect(searchPath(' R&D 예산은? ')).toBe('/search?q=R%26D+%EC%98%88%EC%82%B0%EC%9D%80%3F')
  })
})
