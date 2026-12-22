import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const state = vi.hoisted(() => ({ wiki: null, error: null }))
vi.mock('../queries', () => ({
  useWiki: () => ({
    data: state.wiki,
    isLoading: false,
    isError: !state.wiki || Boolean(state.error),
    error: state.error,
    refetch: async () => {},
  }),
  useWikis: () => ({ data: { items: [] } }),
  useWikiSpaces: () => ({ data: [{ scopeKey: 'team-a', name: '인사팀' }] }),
}))
vi.mock('./MermaidBlock', () => ({ default: () => null }))
vi.mock('./WikiRelationGraphDialog', () => ({ default: () => null }))
vi.mock('./WikiSourcePreviewModal', () => ({ default: () => null }))
// 화면 이동 상태(state)는 그린 HTML 에 남지 않는다. 링크가 넘기는 상태를 적어 두게 바꿔 본다.
vi.mock('react-router-dom', async (importOriginal) => {
  const actual = await importOriginal()
  return {
    ...actual,
    Link: ({ to, state, children, ...rest }) => (
      <a href={to} data-state={state ? JSON.stringify(state) : undefined} {...rest}>
        {children}
      </a>
    ),
  }
})
vi.mock('@/components/ui', async () => ({
  EmptyState: (await vi.importActual('@/components/ui/EmptyState')).default,
  useToast: () => ({ error: () => {} }),
}))

import WikiDetail from './WikiDetail'

const render = (props) =>
  renderToStaticMarkup(
    <MemoryRouter>
      <WikiDetail wikiId="1" {...props} />
    </MemoryRouter>,
  )

beforeEach(() => {
  state.error = null
  state.wiki = {
    wikiId: '1',
    scopeKey: 'team-a',
    title: '휴가 규정',
    category: { name: '인사' },
    contentMarkdown: '# 휴가 규정\n\n연차는 15일입니다.[^1]\n\n[^1]: 취업규칙.pdf, 제32조 — "15일"',
    evidenceDocuments: [
      { documentId: '7', originalFileName: '취업규칙.pdf' },
      { documentId: '8', originalFileName: '읽기만_한_문서.docx' },
    ],
    relatedWikis: [{ wikiId: '2', title: '복지 포인트 안내' }],
    updatedAt: '2025-12-14T03:00:00Z',
  }
})

describe('WikiDetail', () => {
  it('제목과 한 줄 정보 다음에 바로 본문이 나오고, 제목은 한 번만 나온다', () => {
    const html = render()
    expect(html.match(/휴가 규정<\/h1>/g)).toHaveLength(1)
    const order = ['휴가 규정</h1>', '2025년 12월 14일에 바뀜', '연차는 15일입니다.', '읽기만_한_문서.docx'].map((text) =>
      html.indexOf(text),
    )
    expect(order).toEqual([...order].sort((left, right) => left - right))
    expect(order).not.toContain(-1)
  })

  it('본문에서 쓴 문서는 문장을 칠하는 단추가 되고, 원본은 따로 열 수 있다', () => {
    const html = render()
    expect(html).toMatch(/aria-pressed="false"[^>]*>.*?취업규칙\.pdf/)
    expect(html.match(/aria-pressed/g)).toHaveLength(1)
    expect(html).toContain('취업규칙.pdf 원본 보기')
    expect(html).toContain('읽기만_한_문서.docx 원본 보기')
  })

  it('인용한 원문은 그 근거 문서 아래에 한 번만 보여 준다', () => {
    const html = render()
    const sources = html.slice(html.indexOf('<footer'))
    expect(sources).toMatch(/취업규칙\.pdf.*제32조.*“15일”.*읽기만_한_문서\.docx/)
    expect(html).not.toContain('인용한 원문 모두 보기')
  })

  it('근거 문서 목록에 없는 파일을 인용했으면 그 원문도 남긴다', () => {
    state.wiki = { ...state.wiki, evidenceDocuments: [], relatedWikis: [] }
    const sources = render().split('<footer')[1]
    expect(sources).toContain('취업규칙.pdf')
    expect(sources).toContain('“15일”')
    expect(sources).toContain('지금은 없는 파일')
  })

  it('본문 문단이 화면보다 좁게 접히지 않는다', () => {
    expect(render()).not.toContain('max-w-[64ch]')
  })

  it('어느 공간의 위키인지 적는다', () => {
    expect(render()).toContain('>인사팀</span>')
  })

  it('고칠 수 있는 사람에게만 AI로 고치기를 보여 준다', () => {
    expect(render()).not.toContain('AI로 고치기')
    expect(render({ onEdit: () => {} })).toContain('AI로 고치기')
  })

  it('관련 위키로 바로 갈 수 있다', () => {
    expect(render()).toContain('href="/wiki/2"')
  })

  it('이 페이지에 대해 문의하면 보던 위키와 그 공간을 채워 넘긴다', () => {
    const link = render().match(/<a href="\/inquiries\/new" data-state="([^"]*)"[^>]*>(.*?)<\/a>/)
    expect(link[2]).toContain('이 페이지에 대해 문의')
    expect(JSON.parse(link[1].replaceAll('&quot;', '"')).inquiryDraft).toEqual({
      title: '「휴가 규정」 문의',
      content: '위키 「휴가 규정」 페이지를 보고 묻습니다.\n\n',
      scopeKey: 'team-a',
    })
  })

  it('찾을 수 없는 위키는 이유를 알려 준다', () => {
    state.wiki = null
    state.error = { status: 404, code: 'NOT_FOUND' }
    const html = render()
    expect(html).toContain('위키를 찾을 수 없습니다')
    expect(html).not.toContain('다시 시도')
  })

  it('잠깐 불러오지 못한 위키는 없다고 하지 않고 다시 시도하게 한다', () => {
    state.wiki = null
    state.error = { status: 503, code: 'SERVICE_UNAVAILABLE' }
    const html = render()
    expect(html).not.toContain('위키를 찾을 수 없습니다')
    expect(html).toContain('위키를 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
  })

  it('보던 위키는 다시 받다가 잠깐 실패해도 그대로 보인다', () => {
    state.error = { status: 503, code: 'SERVICE_UNAVAILABLE' }
    const html = render()
    expect(html).toContain('휴가 규정')
    expect(html).not.toContain('위키를 찾을 수 없습니다')
  })
})
