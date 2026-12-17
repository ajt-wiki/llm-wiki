import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it } from 'vitest'
import InquiryTable from './InquiryTable'

const render = (inquiry) =>
  renderToStaticMarkup(
    <MemoryRouter>
      <InquiryTable
        inquiries={[
          {
            inquiryId: '3',
            title: '메일이 열리지 않습니다',
            priority: 'normal',
            status: 'pending',
            author: { name: '홍길동', department: { name: '개발팀' } },
            assignee: { name: '김관리', department: { name: '인사팀' } },
            createdAt: '2026-12-14T01:00:00Z',
            ...inquiry,
          },
        ]}
      />
    </MemoryRouter>,
  )

describe('InquiryTable', () => {
  it('제목을 누르면 문의를 연다', () => {
    const html = render()
    expect(html).toContain('href="/admin/inquiries/3"')
    expect(html).toContain('답변 대기')
    expect(html).toContain('12월 14일')
  })

  it('급한 문의만 중요도를 강조한다', () => {
    expect(render({ priority: 'high' })).toContain('text-rose-700')
    expect(render({ priority: 'normal' })).not.toContain('text-rose-700')
    expect(render({ priority: 'low' })).not.toContain('text-rose-700')
  })

  it('부서가 없거나 담당자가 없어도 빈 괄호나 undefined를 적지 않는다', () => {
    const html = render({ author: { name: '이지은', department: null }, assignee: null })
    expect(html).toContain('이지은')
    expect(html).not.toContain('undefined')
    expect(html).not.toContain('(')
  })
})
