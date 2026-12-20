import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import WikiAgentChat from './WikiAgentChat'

const state = vi.hoisted(() => ({ chat: {} }))
vi.mock('@/components/ui', async (importOriginal) => ({ ...(await importOriginal()), useToast: () => ({ error: () => {} }) }))
vi.mock('../queries', () => ({
  useWikiChatMessages: () => state.chat,
  useSendWikiChatMessage: () => ({ isPending: false, mutate: () => {} }),
  useWiki: () => ({ data: { scopeKey: 'S-hr' } }),
  useWikiSpaces: () => ({ data: [{ scopeKey: 'S-hr', name: '인사 규정' }] }),
}))

const message = (id, content, senderType = 'admin') => ({ messageId: String(id), senderType, content, createdAt: '2026-12-14T03:00:00Z' })
const render = () =>
  renderToStaticMarkup(
    <MemoryRouter>
      <WikiAgentChat wikiId="101" />
    </MemoryRouter>,
  )

beforeEach(() => {
  state.chat = {
    isLoading: false,
    hasNextPage: false,
    data: {
      pages: [
        { items: [message(3, '세 번째'), message(4, '네 번째', 'agent')], page: 1, size: 2, totalCount: 4, totalPages: 2 },
        { items: [message(1, '첫 번째'), message(2, '두 번째', 'agent')], page: 2, size: 2, totalCount: 4, totalPages: 2 },
      ],
    },
  }
})

describe('AI로 고치기 대화', () => {
  it('받은 쪽들을 오래된 말부터 차례로 보여 준다', () => {
    const html = render()
    const order = ['첫 번째', '두 번째', '세 번째', '네 번째'].map((text) => html.indexOf(text))
    expect(order).toEqual([...order].sort((left, right) => left - right))
    expect(order[0]).toBeGreaterThan(-1)
  })

  it('더 오래된 대화가 남았으면 위에 불러올 단추를 둔다', () => {
    expect(render()).not.toContain('이전 대화 보기')
    state.chat.hasNextPage = true
    const html = render()
    expect(html).toContain('이전 대화 보기')
    expect(html.indexOf('이전 대화 보기')).toBeLessThan(html.indexOf('첫 번째'))
  })

  it('지난 대화를 불러오지 못했으면 처음인 것처럼 예를 보이지 않고 다시 시도하게 한다', () => {
    state.chat = { isLoading: false, isError: true, error: { status: 500 }, data: undefined, refetch: async () => {} }
    const html = render()
    expect(html).toContain('지난 대화를 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
    expect(html).not.toContain('신청 기한을 3일 전에서')
  })
})
