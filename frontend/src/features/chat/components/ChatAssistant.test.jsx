import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'
import { MessageBubble } from './ChatAssistant'

vi.mock('@/features/wiki/components/WikiSourcePreviewModal', () => ({ default: () => null }))

const render = (message) =>
  renderToStaticMarkup(
    <MemoryRouter>
      <MessageBubble message={message} onNavigate={() => {}} />
    </MemoryRouter>,
  )

describe('AI 대화창의 답', () => {
  it('근거 위키 아래에 그 위키가 기댄 원본 문서를 눌러 볼 수 있게 둔다', () => {
    const html = render({
      id: 'a-1',
      role: 'assistant',
      content: '3일 전까지 신청합니다.',
      sources: [{
        type: 'wiki',
        wikiId: '101',
        title: '휴가 규정',
        evidenceDocuments: [
          { documentId: '7', originalFileName: '취업규칙.pdf', downloadUrl: '/api/v1/documents/7/file' },
          { documentId: '8', originalFileName: '연차_안내.docx', downloadUrl: '/api/v1/documents/8/file' },
        ],
      }],
    })
    expect(html).toContain('href="/wiki/101"')
    expect(html).toMatch(/<button[^>]*>.*취업규칙\.pdf.*<\/button>/)
    expect(html).toContain('연차_안내.docx')
  })

  it('원본 문서가 없는 근거(지난 대화, 일정)는 문서 칸을 그리지 않는다', () => {
    const html = render({
      id: 'a-2',
      role: 'assistant',
      content: '회의는 3시입니다.',
      sources: [{ type: 'schedule', scheduleId: '31', title: '사내 주요 일정' }, { type: 'wiki', wikiId: '101', title: '휴가 규정' }],
    })
    expect(html).toContain('사내 주요 일정')
    expect(html).not.toContain('근거 원본 문서')
  })

  it('지워진 위키도 위키 출처로 보여 주되 누를 수 없게 둔다', () => {
    const html = render({
      id: 'a-3',
      role: 'assistant',
      content: '3일 전까지 신청합니다.',
      sources: [{ type: 'wiki', title: '옛 휴가 규정' }, { type: 'wiki', title: '옛 근태 규정' }],
    })
    expect(html.match(/위키 출처/g)).toHaveLength(2)
    expect(html).not.toContain('일정 출처')
    expect(html).not.toContain('href="/wiki/')
  })
})
