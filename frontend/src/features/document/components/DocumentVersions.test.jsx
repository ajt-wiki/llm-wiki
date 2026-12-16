import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import { VersionList } from './DocumentVersionHistory'
import { SimilarDocumentMessage } from './SimilarDocumentNotice'

const version = (versionNo, current) => ({
  versionNo,
  current,
  originalFileName: `취업규칙_v${versionNo}.hwp`,
  uploadedBy: { userId: '1', name: '김관리' },
  uploadedAt: '2026-12-16T01:00:00Z',
})

describe('버전 기록', () => {
  it('지난 버전만 되돌릴 수 있고, 모든 버전을 받을 수 있다', () => {
    const html = renderToStaticMarkup(
      <VersionList versions={[version(2, true), version(1, false)]} onRestore={() => {}} />,
    )

    expect(html).toContain('1번째 버전으로 되돌리기')
    expect(html).not.toContain('2번째 버전으로 되돌리기')
    expect(html).toContain('1번째 버전 다운로드')
    expect(html).toContain('2번째 버전 다운로드')
  })

  it('고칠 수 없는 사람에게는 되돌리기를 보여 주지 않는다', () => {
    const html = renderToStaticMarkup(<VersionList versions={[version(2, true), version(1, false)]} />)

    expect(html).not.toContain('되돌리기')
    expect(html).toContain('1번째 버전 다운로드')
  })
})

describe('비슷한 자료 안내', () => {
  const candidate = { documentId: '3', originalFileName: '취업규칙.hwp', versionNo: 1 }

  it('이름이 비슷하면 새 버전인지 다른 자료인지 고르게 한다', () => {
    const html = renderToStaticMarkup(<SimilarDocumentMessage candidate={{ ...candidate, match: 'same_name' }} />)

    expect(html).toContain('「취업규칙.hwp」의 새 버전인가요?')
    expect(html).toContain('새 버전으로 올리기')
    expect(html).toContain('다른 자료')
  })

  it('내용까지 같으면 합치기를 권하지 않는다', () => {
    const html = renderToStaticMarkup(<SimilarDocumentMessage candidate={{ ...candidate, match: 'same_file' }} />)

    expect(html).toContain('내용이 같은 파일')
    expect(html).not.toContain('새 버전으로 올리기')
  })
})
