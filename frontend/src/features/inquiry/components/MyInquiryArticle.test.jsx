import { renderToStaticMarkup } from 'react-dom/server'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { describe, expect, it, vi } from 'vitest'

vi.mock('@/hooks/useAuth', () => ({ useAuth: () => ({ user: { userId: '1' }, isSuperAdmin: false }) }))
vi.mock('@/components/ui/toast/useToast', () => ({ useToast: () => ({}) }))

import MyInquiryArticle from './MyInquiryArticle'

const render = (inquiry) =>
  renderToStaticMarkup(
    <QueryClientProvider client={new QueryClient()}>
      <MyInquiryArticle
        inquiry={{
          inquiryId: '5',
          title: '연차 문의',
          content: '남은 연차는 돈으로 받나요?',
          status: 'pending',
          author: { userId: '1', name: '홍길동' },
          assignee: { assigneeId: '3', name: '김관리' },
          createdAt: '2026-12-14T01:00:00Z',
          ...inquiry,
        }}
        onWithdrawn={() => {}}
      />
    </QueryClientProvider>,
  )

describe('내가 보낸 문의', () => {
  it('답을 받기 전에는 담당자를 바꾸거나 문의를 거둘 수 있다', () => {
    const html = render()
    expect(html).toContain('담당자 바꾸기')
    expect(html).toContain('문의 거두기')
  })

  it('답을 받은 문의는 그대로 둔다', () => {
    const html = render({ status: 'done', answer: { content: '네, 받습니다.', createdAt: '2026-12-15T01:00:00Z' } })
    expect(html).not.toContain('담당자 바꾸기')
    expect(html).not.toContain('문의 거두기')
    expect(html).toContain('네, 받습니다.')
  })
})
