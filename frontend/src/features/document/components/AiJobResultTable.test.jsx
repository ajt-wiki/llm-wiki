import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it } from 'vitest'
import { scrollsOnPhone, visibleOnPhone } from '@/components/ui/narrowTable.testUtil'
import AiJobResultTable from './AiJobResultTable'

const job = { jobId: '9', createdAt: '2026-12-14T15:05:00', status: 'completed' }
const result = { documentId: '1', status: 'completed', changeType: 'document_replaced', originalFileName: '취업규칙.pdf' }
const document = {
  documentId: '1',
  originalFileName: '취업규칙.pdf',
  fileSize: 1048576,
  scopeKey: 'S-hr',
  spaceName: '인사 규정',
  relatedWikis: [{ wikiId: '21', title: '휴가 규정' }],
}

const render = (rows, docById = { 1: document }) =>
  renderToStaticMarkup(
    <MemoryRouter>
      <AiJobResultTable rows={rows} docById={docById} onOpen={() => {}} />
    </MemoryRouter>,
  )

describe('AiJobResultTable', () => {
  it('어떤 자료를 언제 어떻게 했고 어느 위키가 바뀌었는지 한 줄에 적는다', () => {
    const html = render([{ job, result }])
    expect(html).toContain('취업규칙')
    expect(html).toContain('12월 14일 오후 3:05')
    expect(html).toContain('교체')
    expect(html).toContain('인사 규정')
    expect(html).toContain('href="/wiki/21"')
    expect(html).toContain('완료')
  })

  it('지워진 자료도 작업할 때의 이름으로 남는다', () => {
    const html = render([{ job, result: { ...result, changeType: 'document_removed' } }], {})
    expect(html).toContain('취업규칙')
    expect(html).toContain('지워진 자료')
    expect(html).not.toContain('undefined')
  })

  it('한 자료를 여러 번 작업했으면 줄도 여러 개다', () => {
    const html = render([
      { job, result },
      { job: { ...job, jobId: '8', createdAt: '2026-12-11T09:00:00' }, result: { ...result, status: 'failed' } },
    ])
    expect(html).toContain('12월 11일 오전 9:00')
    expect(html).toContain('실패')
  })

  it('휴대폰에서는 옆으로 밀지 않아도 결과와 바뀐 위키가 파일 이름 아래에 보인다', () => {
    const html = render([{ job, result }])
    expect(scrollsOnPhone(html)).toBe(false)
    const phone = visibleOnPhone(html)
    for (const text of ['취업규칙', '결과', '완료', 'href="/wiki/21"', '12월 14일 오후 3:05']) expect(phone).toContain(text)
  })
})
