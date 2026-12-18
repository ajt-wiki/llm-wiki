import { describe, expect, it } from 'vitest'
import { numberSources, quotesBySource } from './evidence'

const documents = [
  { documentId: '1', originalFileName: '취업규칙_2026개정.pdf' },
  { documentId: '33', originalFileName: '연차_사용_안내.docx' },
]

describe('numberSources', () => {
  it('각주마다 근거 문서의 번호를 붙인다 — 같은 문서에서 나온 각주는 번호가 같다', () => {
    const { byLabel } = numberSources(
      {
        1: { source: '취업규칙_2026개정.pdf', location: '제32조', quote: '15일' },
        2: { source: '연차_사용_안내.docx' },
        3: { source: '취업규칙_2026개정.pdf', location: '제33조' },
      },
      documents,
    )
    expect(Object.values(byLabel).map((note) => note.number)).toEqual([1, 2, 1])
    expect(byLabel[1]).toMatchObject({ documentId: '1', quote: '15일' })
  })

  it('예전 각주의 document-33 은 문서 번호로 찾는다', () => {
    expect(numberSources({ 1: { source: 'document-33' } }, documents).byLabel[1]).toMatchObject({
      number: 2,
      documentId: '33',
    })
  })

  it('맥에서 올린 파일 이름처럼 자모가 풀린 글자도 같은 이름으로 본다', () => {
    const { byLabel } = numberSources({ 1: { source: '취업규칙_2026개정.pdf'.normalize('NFD') } }, documents)
    expect(byLabel[1].documentId).toBe('1')
  })

  it('근거 문서 목록에 없는 출처는 이어지는 번호를 주고 문서와 잇지 않는다', () => {
    const { byLabel } = numberSources({ a: { source: '지워진 문서.pdf' }, b: { source: null } }, documents)
    expect(byLabel.a).toMatchObject({ number: 3, documentId: null })
    expect(byLabel.b).toMatchObject({ number: 4, documentId: null })
  })

  it('본문에서 쓴 문서만 눌러서 칠할 수 있다', () => {
    const { cited } = numberSources({ 1: { source: '연차_사용_안내.docx' } }, documents)
    expect([...cited]).toEqual(['33'])
  })
})

describe('quotesBySource', () => {
  const group = (footnotes) => quotesBySource(numberSources(footnotes, documents).byLabel)

  it('인용한 원문을 문서마다 모으고 같은 인용은 한 번만 낸다', () => {
    const { quotes } = group({
      1: { source: '취업규칙_2026개정.pdf', location: '제32조', quote: '15일' },
      2: { source: '취업규칙_2026개정.pdf', location: '제32조', quote: '15일' },
      3: { source: '취업규칙_2026개정.pdf', location: '제33조', quote: null },
      4: { source: '연차_사용_안내.docx', location: null, quote: null },
    })
    expect(quotes['1']).toEqual([
      { location: '제32조', quote: '15일' },
      { location: '제33조', quote: null },
    ])
    expect(quotes['33']).toBeUndefined()
  })

  it('근거 문서 목록에 없는 파일의 인용도 잃지 않는다', () => {
    const { missing } = group({ a: { source: '지워진 문서.pdf', location: '2쪽', quote: '3만 원' } })
    expect(missing).toEqual([{ number: 3, name: '지워진 문서.pdf', quotes: [{ location: '2쪽', quote: '3만 원' }] }])
  })
})
