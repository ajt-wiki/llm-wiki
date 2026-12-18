import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import { KeepAllSetting, VersionList } from './DocumentVersionHistory'
import RetentionPreview from './RetentionPreview'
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
    expect(html).toContain('1번째 버전 내려받기')
    expect(html).toContain('2번째 버전 내려받기')
  })

  it('고칠 수 없는 사람에게는 되돌리기를 보여 주지 않는다', () => {
    const html = renderToStaticMarkup(<VersionList versions={[version(2, true), version(1, false)]} />)

    expect(html).not.toContain('되돌리기')
    expect(html).toContain('1번째 버전 내려받기')
  })
})

describe('옛 버전 보관', () => {
  it('파일을 정리한 버전은 기록만 보여 주고 받거나 되돌릴 수 없다', () => {
    const html = renderToStaticMarkup(
      <VersionList
        versions={[version(3, true), version(2, false), { ...version(1, false), fileRemoved: true }]}
        onRestore={() => {}}
      />,
    )

    expect(html).toContain('취업규칙_v1.hwp')
    expect(html).toContain('파일 정리됨')
    expect(html).not.toContain('1번째 버전 내려받기')
    expect(html).not.toContain('1번째 버전으로 되돌리기')
    expect(html).toContain('2번째 버전 내려받기')
  })

  it('공간 관리자는 이 자료만 모두 보관하게 할 수 있다', () => {
    const html = renderToStaticMarkup(<KeepAllSetting keepCount={10} keepAll={false} onChange={() => {}} />)

    expect(html).toContain('모든 버전 보관')
    expect(html).toContain('최근 10개까지 남깁니다')
  })

  it('고칠 수 없는 사람에게는 어떻게 보관하는지만 알려 준다', () => {
    const html = renderToStaticMarkup(<KeepAllSetting keepCount={10} keepAll />)

    expect(html).not.toContain('checkbox')
    expect(html).toContain('모든 버전을 보관합니다')
  })

  it('모두 보관하는 회사면 관리할 수 없는 사람에게 아무 말도 하지 않는다', () => {
    expect(renderToStaticMarkup(<KeepAllSetting keepCount={null} keepAll={false} />)).toBe('')
  })
})

describe('보관 설정 화면', () => {
  it('저장하기 전에 몇 개가 얼마나 지워지는지 보여 준다', () => {
    const html = renderToStaticMarkup(<RetentionPreview preview={{ count: 37, bytes: 440401920 }} />)

    expect(html).toContain('옛 파일 37개(420 MB)를 지웁니다')
  })

  it('지울 것이 없으면 없다고 알려 준다', () => {
    expect(renderToStaticMarkup(<RetentionPreview preview={{ count: 0, bytes: 0 }} />)).toContain('지금 지울 파일은 없습니다')
  })

  it('계산하지 못했으면 저장할 수 없다고 알려 준다', () => {
    expect(renderToStaticMarkup(<RetentionPreview isError />)).toContain('계산하지 못했습니다')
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
