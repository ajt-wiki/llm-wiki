import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it } from 'vitest'
import { scrollsOnPhone, visibleOnPhone } from '@/components/ui/narrowTable.testUtil'
import InquiryTable from './InquiryTable'

const render = (inquiry, props) =>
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
        {...props}
      />
    </MemoryRouter>,
  )

describe('InquiryTable', () => {
  it('제목을 누르면 문의를 연다', () => {
    const html = render()
    expect(html).toContain('href="/admin/inquiries/3"')
    expect(html).toContain('12월 14일')
  })

  it('상태가 섞여 있는 「모두」에서만 상태를 적는다', () => {
    expect(render()).not.toContain('답변 대기')
    expect(render({}, { showStatus: true })).toContain('답변 대기')
  })

  it('보낸 사람이 스스로 정하던 중요도는 보여 주지 않는다', () => {
    expect(render({ priority: 'high' })).not.toContain('중요도')
  })

  it('부서가 없거나 담당자가 없어도 빈 괄호나 undefined를 적지 않는다', () => {
    const html = render({ author: { name: '이지은', department: null }, assignee: null })
    expect(html).toContain('이지은')
    expect(html).not.toContain('undefined')
    expect(html).not.toContain('(')
  })

  it('휴대폰에서는 옆으로 밀지 않아도 상태와 담당자가 문의 제목 아래에 보인다', () => {
    const html = render({}, { showStatus: true })
    expect(scrollsOnPhone(html)).toBe(false)
    const phone = visibleOnPhone(html)
    for (const text of ['메일이 열리지 않습니다', '답변 대기', '담당자', '김관리']) expect(phone).toContain(text)
    // 긴 제목이 한 줄로 늘어나 표를 화면 밖으로 밀지 않게 좁은 화면에서는 줄을 바꾼다.
    expect(html).toMatch(/<td class="[^"]*max-sm:whitespace-normal/)
  })
})
