import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it } from 'vitest'
import { scrollsOnPhone, visibleOnDesktop, visibleOnPhone } from '@/components/ui/narrowTable.testUtil'
import MyDocumentTable from './MyDocumentTable'

const base = {
  documentId: '15',
  originalFileName: '출장비_정산_기준.pdf',
  fileSize: 1258291,
  versionNo: 1,
  documentCategoryId: '1',
  documentCategoryName: '회계',
  scopeKey: 'S-hr',
  spaceName: '인사 규정',
  approvalStatus: 'approved',
  status: 'completed',
  relatedWikis: [{ wikiId: '101', title: '출장비 정산' }],
  uploadedAt: '2025-12-14T05:00:00Z',
}
const render = (changes, props) =>
  renderToStaticMarkup(
    <MemoryRouter>
      <MyDocumentTable
        documents={[{ ...base, ...changes }]}
        canManageSpace={() => false}
        onReplace={() => {}}
        onWithdraw={() => {}}
        {...props}
      />
    </MemoryRouter>,
  )

describe('MyDocumentTable', () => {
  it('내가 올린 자료가 어느 위키가 되었는지 바로 열어 본다', () => {
    const html = render()
    expect(html).toContain('href="/wiki/101"')
    expect(html).toContain('인사 규정')
    expect(html).toContain('2025년 12월 14일')
  })

  it('함께 올린 파일은 날짜와 공간, 카테고리를 한 번만 적는다', () => {
    const html = render({}, {
      documents: [base, { ...base, documentId: '16', originalFileName: '식비_기준.pdf' }],
    })
    for (const text of ['2025년 12월 14일', '인사 규정</span>', '>회계<']) {
      expect(visibleOnDesktop(html).split(text)).toHaveLength(2)
    }
    // 휴대폰에서도 묶음의 첫 파일 아래에만 한 번 적는다.
    for (const text of ['2025년 12월 14일', '인사 규정</span>']) expect(visibleOnPhone(html).split(text)).toHaveLength(2)
    expect(html).toContain('2개')
    expect(html).toContain('식비_기준')
  })

  it('다 된 자료는 조용히 두고, 손이 필요한 자료만 눈에 띄게 한다', () => {
    const icon = /lucide-(circle-alert|clock|check)/
    expect(render()).not.toContain('위키에 반영됨')
    expect(render()).not.toMatch(icon)
    expect(render({ relatedWikis: [] })).toContain('위키에 반영됨')
    expect(render({ status: 'failed' })).toMatch(icon)
  })

  it('승인된 자료는 공간의 것이라 올린 사람이 바꾸거나 거둘 수 없다', () => {
    const html = render()
    expect(html).not.toContain('파일 바꾸기')
    expect(html).not.toContain('거두기')
  })

  it('승인을 기다리는 동안에는 파일을 바꾸거나 거둘 수 있다', () => {
    const html = render({ approvalStatus: 'pending', status: 'uploaded', relatedWikis: [] })
    expect(html).toContain('승인 대기')
    expect(html).toContain('파일 바꾸기')
    expect(html).toContain('거두기')
  })

  it('반려된 자료에는 이유를 그대로 보여 주고 다시 올리게 한다', () => {
    const html = render({ approvalStatus: 'rejected', rejectionReason: '지난해 기준입니다.', relatedWikis: [] })
    expect(html).toContain('반려됨')
    expect(html).toContain('지난해 기준입니다.')
    expect(html).toContain('고쳐서 다시 올리기')
  })

  it('원본 문서 상세는 그 공간의 관리자만 열 수 있어 관리자에게만 이름에 링크를 건다', () => {
    expect(render()).not.toContain('/admin/documents/source/15')
    expect(render({}, { canManageSpace: (key) => key === 'S-hr' })).toContain('href="/admin/documents/source/15"')
    expect(
      render({ approvalStatus: 'pending' }, { canManageSpace: (key) => key === 'S-hr' }),
    ).not.toContain('/admin/documents/source/15')
  })

  it('이름이 사라지지 않게 파일 열의 최소 폭을 지킨다', () => {
    expect(render()).toMatch(/<td class="[^"]*cell-file/)
  })

  it('휴대폰에서는 옆으로 밀지 않아도 승인 상태와 손볼 단추가 파일 이름 아래에 보인다', () => {
    const rejected = render({ approvalStatus: 'rejected', rejectionReason: '지난해 기준입니다.', relatedWikis: [] })
    expect(scrollsOnPhone(rejected)).toBe(false)
    const phone = visibleOnPhone(rejected)
    for (const text of ['출장비_정산_기준', '반려됨', '지난해 기준입니다.', '고쳐서 다시 올리기', '거두기', '인사 규정', '2025년 12월 14일']) {
      expect(phone).toContain(text)
    }
    expect(visibleOnPhone(render({ approvalStatus: 'pending', status: 'uploaded', relatedWikis: [] }))).toContain('파일 바꾸기')
    expect(visibleOnPhone(render({ status: 'failed', approvalStatus: 'pending', relatedWikis: [] }))).toContain('파일 바꾸기')
  })
})
