import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import SearchPage from './SearchPage'

const state = vi.hoisted(() => ({ answer: {}, hits: {}, asked: null }))
vi.mock('../queries', () => ({
  useAnswer: (question, { enabled }) => {
    state.asked = enabled ? question : null
    return state.answer
  },
  useSearchHits: () => state.hits,
}))
vi.mock('@/features/wiki/queries', () => ({
  useWiki: () => ({ data: { scopeKey: 'S-hr', updatedAt: '2025-12-14T03:00:00Z' } }),
  useWikiSpaces: () => ({ data: [{ scopeKey: 'S-hr', name: '인사 규정' }] }),
}))
vi.mock('@/features/wiki/components/WikiSourcePreviewModal', () => ({ default: () => null }))

const render = (query) =>
  renderToStaticMarkup(
    <MemoryRouter initialEntries={[`/search?${new URLSearchParams({ q: query })}`]}>
      <SearchPage />
    </MemoryRouter>,
  )

const wiki = {
  kind: 'wiki', id: '101', title: '휴가 규정', text: '연차와 반차 사용 기준', scopeKey: 'S-hr', at: '2025-12-14T03:00:00Z',
}
const file = {
  kind: 'document', id: '2', title: '연차_사용_안내.docx', text: null, scopeKey: 'S-hr', at: '2025-12-14T03:00:00Z',
}

beforeEach(() => {
  state.asked = null
  state.answer = { isFetching: false }
  state.hits = { hits: [wiki, file], isLoading: false, truncated: false }
})

describe('SearchPage', () => {
  it('문장을 적으면 답과 근거 위키가 먼저 나오고 찾은 목록이 이어진다', () => {
    state.answer = {
      data: { answer: '쉬는 날 3일 전까지 신청합니다.', sources: [{ type: 'wiki', wikiId: '101', title: '휴가 규정' }] },
      isFetching: false,
    }
    const html = render('연차는 며칠 전에 신청해야 하나요?')
    expect(state.asked).toBe('연차는 며칠 전에 신청해야 하나요?')
    expect(html.indexOf('쉬는 날 3일 전까지')).toBeLessThan(html.indexOf('_사용_안내.docx'))
    expect(html).toContain('인사 규정 공간, 2025년 12월 14일에 바뀜')
  })

  it('낱말 하나면 AI에게 묻지 않고, 물어볼 단추만 둔다', () => {
    const html = render('연차')
    expect(state.asked).toBeNull()
    expect(html).toContain('AI에게 물어보기')
  })

  it('찾은 낱말에 색을 칠하고 종류마다 개수를 적는다', () => {
    const html = render('연차')
    expect(html).toMatch(/<mark[^>]*>연차<\/mark>와 반차 사용 기준/)
    expect(html).toContain('전체 2')
    expect(html).toContain('위키 1')
    expect(html).toContain('원본 문서 1')
  })

  it('답을 받지 못해도 찾은 목록은 그대로 볼 수 있다', () => {
    state.answer = { isError: true, isFetching: false, error: { message: 'AI 서버가 응답하지 않습니다.' } }
    const html = render('연차 신청 방법')
    expect(html).toContain('답을 받지 못했습니다')
    expect(html).toContain('휴가 규정')
  })

  it('근거를 찾지 못한 답이면 담당자에게 물어볼 길을 준다', () => {
    state.answer = { data: { answer: '관련 자료를 찾지 못했습니다.', sources: [] }, isFetching: false }
    expect(render('연차 신청 방법')).toContain('href="/inquiries/new"')
  })

  it('찾은 자료가 없으면 왜 없을 수 있는지 알려 준다', () => {
    state.hits = { hits: [], isLoading: false, truncated: false }
    expect(render('연차')).toContain('찾은 자료가 없습니다')
  })

  it('찾을 말이 없으면 큰 찾기 칸을 보여 준다', () => {
    expect(render('')).toContain('볼 수 있는 모든 공간에서 찾습니다')
  })
})
