// AI 답을 받지 못했을 때, AI 없이 곧바로 되는 위키 본문 검색으로 답이 있을 만한 위키를 보여 준다.
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const search = vi.hoisted(() => ({ result: { data: undefined }, calls: [] }))
vi.mock('@tanstack/react-query', async (importOriginal) => ({
  ...(await importOriginal()),
  useQuery: (options) => {
    search.calls.push(options)
    return options.enabled === false ? { data: undefined } : search.result
  },
}))
vi.mock('@/features/wiki/components/WikiSourcePreviewModal', () => ({ default: () => null }))

import { MessageBubble } from './ChatAssistant'
import { failedAnswerMessage } from '../failedAnswer'

const QUESTION = '연차는 며칠 전에 신청해야 하나요?'
const render = (message, askedQuestion = null) =>
  renderToStaticMarkup(
    <MemoryRouter>
      <MessageBubble message={message} askedQuestion={askedQuestion} onNavigate={() => {}} />
    </MemoryRouter>,
  )
const page = (items) => ({ data: { items, page: 1, size: 3, totalCount: items.length, totalPages: 1 }, isError: false })
const WIKIS = [
  { wikiId: '101', title: '휴가 규정', spaceName: '인사', scopeKey: 'S-hr' },
  { wikiId: '102', title: '연차 신청 방법', spaceName: '인사', scopeKey: 'S-hr' },
]
const AI_DOWN = { status: 503, code: 'AI_SERVER_UNAVAILABLE', message: '답변을 처리 중 문제가 생겼습니다. 잠시 후 다시 시도해주세요.' }

beforeEach(() => {
  search.result = { data: undefined }
  search.calls = []
})

describe('AI 답을 받지 못했을 때', () => {
  it('실패 안내는 그대로 두고, 질문에 맞는 위키를 눌러 갈 수 있게 보여 준다', () => {
    search.result = page(WIKIS)
    const html = render(failedAnswerMessage(AI_DOWN, QUESTION), QUESTION)

    expect(html).toContain('답변을 처리 중 문제가 생겼습니다')
    expect(html).toContain('이 위키에 답이 있을 수 있습니다')
    expect(html).toContain('href="/wiki/101"')
    expect(html).toContain('href="/wiki/102"')
    expect(html).toContain('연차 신청 방법')
    expect(html).toContain('담당자에게 문의하기')
    // AI 를 다시 부르지 않고, 조사·어미를 뗀 낱말로 위키 본문 검색만 한 번 한다.
    const asked = search.calls.find((options) => options.enabled !== false)
    expect(asked.queryKey).toContain('연차 신청')
    expect(asked.retry).toBe(false)
  })

  it('세 건까지만 보여 준다', () => {
    search.result = page([...WIKIS, { wikiId: '103', title: '반차', spaceName: '인사' }, { wikiId: '104', title: '병가', spaceName: '인사' }])
    const html = render(failedAnswerMessage(AI_DOWN, QUESTION), QUESTION)
    expect(html).toContain('href="/wiki/103"')
    expect(html).not.toContain('href="/wiki/104"')
  })

  it('맞는 위키가 없으면 실패 안내만 둔다', () => {
    search.result = page([])
    const html = render(failedAnswerMessage(AI_DOWN, QUESTION), QUESTION)
    expect(html).toContain('답변을 처리 중 문제가 생겼습니다')
    expect(html).not.toContain('이 위키에 답이 있을 수 있습니다')
    expect(html).toContain('담당자에게 문의하기')
  })

  it('위키 검색마저 실패하면 덧붙는 오류 없이 실패 안내만 둔다', () => {
    search.result = { data: undefined, isError: true, error: { status: 500 } }
    const html = render(failedAnswerMessage(AI_DOWN, QUESTION), QUESTION)
    expect(html).toContain('답변을 처리 중 문제가 생겼습니다')
    expect(html).not.toContain('이 위키에 답이 있을 수 있습니다')
    expect(html).not.toContain('서버 처리 중 문제')
  })

  it.each([
    ['연결이 끊겼을 때', { status: 0, code: 'NETWORK_ERROR', message: '서버에 연결할 수 없습니다.' }],
    ['서버 오류', { status: 500, code: 'INTERNAL_ERROR', message: '서버 처리 중 문제가 발생했습니다.' }],
    ['앞단이 기다리다 끊었을 때', { status: 504, code: 'GATEWAY_TIMEOUT', message: '응답이 너무 늦어 기다리지 못했습니다.' }],
  ])('%s에도 위키를 찾아 준다', (_, error) => {
    expect(failedAnswerMessage(error, QUESTION).wikiFallbackKeyword).toBe('연차 신청')
  })

  it('질문 자체가 잘못된 것(4xx)은 위키를 찾지 않는다', () => {
    const message = failedAnswerMessage({ status: 400, code: 'INVALID_REQUEST', message: '질문은 1000자 이하로 입력해주세요.' }, QUESTION)
    expect(message.content).toBe('질문은 1000자 이하로 입력해주세요.')
    expect(message.wikiFallbackKeyword).toBeNull()
  })
})

describe('AI 답을 받았을 때', () => {
  it('위키 검색을 하지 않고 답만 그대로 보인다', () => {
    search.result = page(WIKIS)
    const html = render({ id: 'a-1', role: 'assistant', content: '3일 전까지 신청합니다.', sources: [] }, QUESTION)
    expect(html).toContain('3일 전까지 신청합니다.')
    expect(html).not.toContain('이 위키에 답이 있을 수 있습니다')
    expect(search.calls.every((options) => options.enabled === false)).toBe(true)
  })
})
