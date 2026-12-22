import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import SearchPage from './SearchPage'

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

const draftOf = (html) =>
  [...html.matchAll(/href="\/inquiries\/new" data-state="([^"]*)"/g)].map(([, state]) =>
    JSON.parse(state.replaceAll('&quot;', '"')).inquiryDraft,
  )

const state = vi.hoisted(() => ({ answer: {}, documents: {}, wikis: {}, asked: null, keyword: null }))
vi.mock('../queries', () => ({
  useAnswer: (question, { enabled }) => {
    state.asked = enabled ? question : null
    return state.answer
  },
  useDocumentHits: () => state.documents,
  useWikiMatches: (keyword) => {
    state.keyword = keyword
    return state.wikis
  },
}))
vi.mock('@/features/wiki/queries', () => ({
  useWiki: () => ({ data: { scopeKey: 'S-hr', updatedAt: '2025-12-14T03:00:00Z' } }),
  useWikiSpaces: () => ({ data: [{ scopeKey: 'S-hr', name: '인사 규정' }] }),
}))
vi.mock('@/features/wiki/components/WikiSourcePreviewModal', () => ({ default: () => null }))

const render = (query, extra = {}) =>
  renderToStaticMarkup(
    <MemoryRouter initialEntries={[`/search?${new URLSearchParams({ q: query, ...extra })}`]}>
      <SearchPage />
    </MemoryRouter>,
  )

const match = {
  wikiId: '101',
  title: '휴가 규정',
  scopeKey: 'S-hr',
  spaceName: '인사 규정',
  section: '이월',
  snippet: '미사용 연차는 다음 해 3월까지 이월할 수 있다.',
  updatedAt: '2025-12-14T03:00:00Z',
}
const file = {
  kind: 'document', id: '2', title: '연차_사용_안내.docx', text: null, scopeKey: 'S-hr', at: '2025-12-14T03:00:00Z',
}
const wikiPage = (items, extra = {}) => ({ items, page: 1, size: 20, totalCount: items.length, totalPages: 1, ...extra })

beforeEach(() => {
  state.asked = null
  state.keyword = null
  state.answer = { isFetching: false }
  state.documents = { hits: [file], isLoading: false, truncated: false }
  state.wikis = { data: { pages: [wikiPage([match])] }, isLoading: false, hasNextPage: false }
})

describe('SearchPage', () => {
  it('문장을 적어도 AI에게 바로 묻지 않고 위키 본문에서 찾은 것을 곧바로 보여 준다', () => {
    const html = render('연차는 며칠 전에 신청해야 하나요?')
    expect(state.asked).toBeNull()
    expect(state.keyword).toBe('연차 신청')
    expect(html).toContain('AI에게 물어보기')
    expect(html).toContain('href="/wiki/101"')
  })

  it('위키 결과는 찾은 본문 토막에 색을 칠하고 공간과 찾은 부분을 적는다', () => {
    const html = render('연차')
    expect(html).toMatch(/미사용 <mark[^>]*>연차<\/mark>는 다음 해 3월까지/)
    expect(html).toContain('인사 규정')
    expect(html).toContain('「이월」 부분')
  })

  it('전체에서는 위키가 원본 문서보다 먼저 오고, 종류마다 개수를 적는다', () => {
    state.wikis = { data: { pages: [wikiPage([match], { totalCount: 23, totalPages: 2 })] }, isLoading: false, hasNextPage: true }
    const html = render('연차')
    expect(html.indexOf('휴가 규정')).toBeLessThan(html.indexOf('_사용_안내.docx'))
    expect(html).toContain('위키 23')
    expect(html).toContain('원본 문서 1')
    expect(html).toContain('전체 24')
  })

  it('위키가 더 있으면 더 볼 단추를 둔다', () => {
    expect(render('연차')).not.toContain('위키 더 보기')
    state.wikis = { data: { pages: [wikiPage([match], { totalCount: 23, totalPages: 2 })] }, isLoading: false, hasNextPage: true }
    expect(render('연차')).toContain('위키 더 보기')
  })

  it('AI에게 물어보면 답과 근거가 찾은 목록 위에 나온다', () => {
    state.answer = {
      data: { answer: '쉬는 날 3일 전까지 신청합니다.', sources: [{ type: 'wiki', wikiId: '101', title: '휴가 규정' }] },
      isFetching: false,
    }
    const html = render('연차는 며칠 전에 신청해야 하나요?', { ask: '1' })
    expect(state.asked).toBe('연차는 며칠 전에 신청해야 하나요?')
    expect(html.indexOf('쉬는 날 3일 전까지')).toBeLessThan(html.indexOf('_사용_안내.docx'))
    expect(html).toContain('인사 규정 공간, 2025년 12월 14일에 바뀜')
  })

  it('답의 근거 위키마다 그 위키가 기댄 원본 문서를 눌러 볼 수 있게 둔다', () => {
    state.answer = {
      data: {
        answer: '쉬는 날 3일 전까지 신청합니다.',
        sources: [{
          type: 'wiki',
          wikiId: '101',
          title: '휴가 규정',
          evidenceDocuments: [{ documentId: '7', originalFileName: '취업규칙.pdf', downloadUrl: '/api/v1/documents/7/file' }],
        }],
      },
      isFetching: false,
    }
    const html = render('연차 신청 방법', { ask: '1' })
    expect(html).toMatch(/<button[^>]*>.*취업규칙\.pdf.*<\/button>/)
  })

  it('답을 받지 못해도 찾은 목록은 그대로 볼 수 있다', () => {
    state.answer = { isError: true, isFetching: false, error: { message: 'AI 서버가 응답하지 않습니다.' } }
    const html = render('연차 신청 방법', { ask: '1' })
    expect(html).toContain('답을 받지 못했습니다')
    expect(html).toContain('휴가 규정')
  })

  it('근거를 찾지 못한 답이면 담당자에게 물어볼 길을 주고, 물은 말을 채워 둔다', () => {
    state.answer = { data: { answer: '관련 자료를 찾지 못했습니다.', sources: [] }, isFetching: false }
    expect(draftOf(render('연차 신청 방법', { ask: '1' }))[0]).toEqual({ title: '연차 신청 방법', content: '연차 신청 방법' })
  })

  it('근거가 있는 답이어도 부족하면 물은 말을 채워 담당자에게 물을 수 있다', () => {
    state.answer = {
      data: { answer: '쉬는 날 3일 전까지 신청합니다.', sources: [{ type: 'wiki', wikiId: '101', title: '휴가 규정' }] },
      isFetching: false,
    }
    expect(draftOf(render('반차도 3일 전에 신청하나요?', { ask: '1' }))[0]).toEqual({
      title: '반차도 3일 전에 신청하나요?',
      content: '반차도 3일 전에 신청하나요?',
    })
  })

  it('찾은 자료가 있어도 목록 끝에서 찾던 말을 채워 담당자에게 물을 수 있다', () => {
    const html = render('출장비 정산')
    expect(state.asked).toBeNull()
    expect(html).toContain('찾는 내용이 없으면')
    expect(html.indexOf('찾는 내용이 없으면')).toBeGreaterThan(html.indexOf('_사용_안내.docx'))
    expect(draftOf(html)).toEqual([{ title: '출장비 정산', content: '출장비 정산' }])
  })

  it('찾은 자료가 없을 때 담당자에게 물으면 찾던 말을 채워 둔다', () => {
    state.documents = { hits: [], isLoading: false, truncated: false }
    state.wikis = { data: { pages: [wikiPage([])] }, isLoading: false, hasNextPage: false }
    expect(draftOf(render('출장비 정산'))).toContainEqual({ title: '출장비 정산', content: '출장비 정산' })
  })

  it('찾은 자료가 없으면 왜 없을 수 있는지 알려 준다', () => {
    state.documents = { hits: [], isLoading: false, truncated: false }
    state.wikis = { data: { pages: [wikiPage([])] }, isLoading: false, hasNextPage: false }
    expect(render('연차')).toContain('찾은 자료가 없습니다')
  })

  it('찾을 말이 없으면 큰 찾기 칸을 보여 준다', () => {
    expect(render('')).toContain('볼 수 있는 모든 공간에서 찾습니다')
  })

  it('위키 찾기가 실패하고 원본 문서도 없으면 찾은 것이 없다고 하지 않고 다시 찾게 한다', () => {
    state.documents = { hits: [], isLoading: false, truncated: false, refetch: async () => {} }
    state.wikis = { data: undefined, isLoading: false, isError: true, refetch: async () => {} }
    const html = render('연차')
    expect(html).not.toContain('찾은 자료가 없습니다')
    expect(html).toContain('자료를 찾는 중에 문제가 생겼습니다')
    expect(html).toContain('다시 시도')
  })
})
