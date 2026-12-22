// 본문 내부 링크(`pages/{...}.md`)의 마지막 세그먼트는 에이전트 발급 pageKey 또는
// 구형 wikiId 다. S15P11B106-280 이후 pageKey 가 기본이 되면서 wikiId 로만 대조하던
// 화면이 모든 내부 링크를 취소선 처리했다 — 그 회귀를 고정한다. (S15P11B106-300)
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'

vi.mock('./MermaidBlock', () => ({ default: () => null }))

import { extractHeadings } from '../headings'
import { EvidenceContext } from './EvidenceContext'
import WikiMarkdown from './WikiMarkdown'

function render(markdown, wikiIdByPageKey) {
  return renderToStaticMarkup(
    <MemoryRouter>
      <WikiMarkdown markdown={markdown} wikiIdByPageKey={wikiIdByPageKey} />
    </MemoryRouter>,
  )
}

describe('WikiMarkdown 내부 링크', () => {
  it('pageKey 링크를 해당 wikiId 상세 주소로 되돌린다', () => {
    const html = render(
      '[휴가 규정](pages/a1b2c3d4e5f6.md)',
      new Map([['a1b2c3d4e5f6', '5']]),
    )

    expect(html).toContain('href="/wiki/5"')
  })

  it('구형 wikiId 링크도 계속 동작한다', () => {
    const html = render('[휴가 규정](pages/5.md)', new Map([['5', '5']]))

    expect(html).toContain('href="/wiki/5"')
  })

  it('매핑에 없는 내부 링크는 클릭 불가 안내로 남는다', () => {
    const html = render('[없는 문서](pages/ghost.md)', new Map())

    expect(html).not.toContain('href="/wiki/')
    expect(html).toContain('line-through')
  })
})

describe('WikiMarkdown 제목', () => {
  it('되풀이되는 제목에도 목차와 같은 id를 붙인다', () => {
    const markdown = '## 연차\n\n### 예외\n\n## 병가\n\n### 예외\n\n본문[^1]\n\n[^1]: 가.pdf'
    const html = render(markdown)
    const ids = [...html.matchAll(/<h[1-3] id="(wiki-h-[^"]*)"/g)].map((match) => match[1])

    expect(ids).toEqual(extractHeadings(markdown).map((heading) => heading.id))
    expect(new Set(ids).size).toBe(4)
  })
})

describe('WikiMarkdown 근거', () => {
  const markdown = '연차는 15일입니다.[^1] 3일 전까지 신청합니다.[^2]\n\n[^1]: 가.pdf, 제32조 — "15일"\n[^2]: 나.docx'
  const byLabel = {
    1: { number: 1, documentId: '1', source: '가.pdf', location: '제32조', quote: '15일' },
    2: { number: 2, documentId: '2', source: '나.docx' },
  }
  const renderWith = (value) =>
    renderToStaticMarkup(
      <MemoryRouter>
        <EvidenceContext value={value}>
          <WikiMarkdown markdown={markdown} />
        </EvidenceContext>
      </MemoryRouter>,
    )

  it('고른 근거 문서에서 나온 문장만 칠한다', () => {
    const html = renderWith({ byLabel, activeId: '2', onSelect: () => {} })
    expect(html).toMatch(/<mark data-active="true"[^>]*>3일 전까지 신청합니다\.<\/mark>/)
    expect(html.match(/data-active/g)).toHaveLength(1)
  })

  it('번호가 앞 글자와 떨어져 다음 줄로 넘어가지 않는다', () => {
    const html = renderWith({ byLabel, activeId: null, onSelect: () => {} })
    expect(html).toMatch(/<sup[^>]*>\u2060/)
  })

  it('지금 근거 문서 목록에 없는 파일을 인용했으면 그렇다고 알려 준다', () => {
    const gone = { ...byLabel, 2: { number: 3, documentId: null, source: '나_예전판.docx' } }
    const html = renderWith({ byLabel: gone, activeId: null, onSelect: () => {} })
    expect(html.match(/지금은 근거 문서에 없는 파일/g)).toHaveLength(1)
  })

  it('위키 화면에서는 인용문 목록을 본문에 두지 않는다 — 아래 근거 문서에 있다', () => {
    expect(renderWith({ byLabel, activeId: null, onSelect: () => {} })).not.toContain('data-footnotes')
  })

  it('근거 문서 목록이 없는 미리보기에서는 각주 번호와 목록을 그대로 보여 준다', () => {
    const html = renderWith(null)
    expect(html).toContain('<section data-footnotes')
  })
})
