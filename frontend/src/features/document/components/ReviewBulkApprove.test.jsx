import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import { BulkApproveBar, BulkApproveFailures, BulkApproveNames } from './ReviewBulkApprove'

const doc = (id, name = `${id}.pdf`) => ({ documentId: id, originalFileName: name, contentHash: `hash-${id}` })
const noop = () => {}
const text = (html) => html.replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ').trim()

describe('고른 자료 승인 줄', () => {
  it('아무것도 고르지 않았으면 모두 선택만 있고 승인 단추는 없다', () => {
    const html = renderToStaticMarkup(<BulkApproveBar count={3} checkedCount={0} onToggleAll={noop} onApprove={noop} />)
    expect(html).toContain('모두 선택')
    expect(html).not.toMatch(/checked=""/)
    expect(html).not.toContain('승인</button>')
  })

  it('고르면 고른 수를 적은 승인 단추가 나온다', () => {
    const html = renderToStaticMarkup(<BulkApproveBar count={3} checkedCount={2} onToggleAll={noop} onApprove={noop} />)
    expect(text(html)).toContain('선택한 2개 승인')
    expect(html).not.toMatch(/checked=""/)
  })

  it('보이는 자료를 모두 골랐으면 모두 선택이 켜져 있다', () => {
    const html = renderToStaticMarkup(<BulkApproveBar count={3} checkedCount={3} onToggleAll={noop} onApprove={noop} />)
    expect(html).toMatch(/checked=""/)
  })

  it('승인하는 동안에는 다시 누를 수 없다', () => {
    const html = renderToStaticMarkup(<BulkApproveBar count={3} checkedCount={2} pending onToggleAll={noop} onApprove={noop} />)
    expect(html).toMatch(/<input[^>]*disabled=""/)
    expect(html).toMatch(/<button[^>]*disabled=""/)
  })
})

describe('승인할 자료 이름', () => {
  it('다섯 개까지 이름을 적고 나머지는 개수로 줄인다', () => {
    const documents = Array.from({ length: 7 }, (_, index) => doc(String(index + 1)))
    const html = text(renderToStaticMarkup(<BulkApproveNames documents={documents} />))
    expect(html).toContain('1.pdf')
    expect(html).toContain('5.pdf')
    expect(html).not.toContain('6.pdf')
    expect(html).toContain('외 2개')
  })
})

describe('승인하지 못한 자료', () => {
  it('몇 개를 승인하고 몇 개가 실패했는지, 실패한 자료마다 이름과 이유를 적고 다시 시도하게 한다', () => {
    const result = {
      approved: [doc('1'), doc('2'), doc('3'), doc('4'), doc('5')],
      failed: [
        { document: doc('6', '연차.docx'), message: '확인하는 동안 파일이 바뀌었습니다. 자료를 다시 열어 확인해주세요.' },
        { document: doc('7', '배포절차.md'), message: '승인을 기다리는 자료가 아닙니다.' },
      ],
    }
    const html = renderToStaticMarkup(<BulkApproveFailures result={result} onRetry={noop} onOpen={noop} onDismiss={noop} />)
    expect(text(html)).toContain('5개 승인, 2개는 실패')
    expect(text(html)).toContain('연차.docx — 확인하는 동안 파일이 바뀌었습니다.')
    expect(text(html)).toContain('배포절차.md — 승인을 기다리는 자료가 아닙니다.')
    expect(html).toContain('다시 시도')
    expect(html).toContain('role="alert"')
  })
})

describe('하나씩 승인해야 하는 자료', () => {
  it('비슷한 자료가 있어 남긴 자료는 이름을 눌러 열게 하고, 실패가 없으면 다시 시도를 두지 않는다', () => {
    const result = { approved: [doc('1')], held: [doc('2', '취업규칙_개정.pdf')], failed: [] }
    const html = renderToStaticMarkup(<BulkApproveFailures result={result} onRetry={noop} onOpen={noop} onDismiss={noop} />)
    expect(text(html)).toContain('1개 승인, 1개는 하나씩 승인해야 합니다')
    expect(text(html)).toContain('취업규칙_개정.pdf — 비슷한 자료가 있어 하나씩 승인해야 합니다')
    expect(html).toMatch(/<button[^>]*>취업규칙_개정.pdf<\/button>/)
    expect(html).not.toContain('다시 시도')
    expect(html).not.toContain('role="alert"')
  })
})
