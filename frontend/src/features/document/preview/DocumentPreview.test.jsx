import { renderToStaticMarkup } from 'react-dom/server'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import DocumentPreview from './DocumentPreview'

// api/client.js 는 오류를 { status, code, message } 로 바꿔 넘긴다. error.response 는 없다.
let previewError = null
vi.mock('./useDocumentPreview', () => ({
  useDocumentPreview: () => ({ kind: 'pdf', blob: null, isLoading: false, error: previewError }),
}))

const render = () => renderToStaticMarkup(<DocumentPreview documentId="7" fileName="취업규칙.pdf" />)

describe('원본 미리보기를 열지 못했을 때', () => {
  beforeEach(() => {
    previewError = null
  })

  it('볼 권한이 없으면 그렇다고 알린다', () => {
    previewError = { status: 403, code: 'FORBIDDEN', message: '권한이 없습니다.' }
    expect(render()).toContain('이 문서를 볼 권한이 없습니다.')
  })

  it('파일이 지워졌다는 등 서버가 준 까닭을 그대로 보여 준다', () => {
    previewError = { status: 410, code: 'VERSION_FILE_REMOVED', message: '보관 기간이 지나 파일을 정리한 버전입니다.' }
    const html = render()
    expect(html).toContain('보관 기간이 지나 파일을 정리한 버전입니다.')
    expect(html).not.toContain('잠시 후 다시 열거나')
  })

  it('연결이 끊긴 것처럼 까닭을 모르면 다시 열어 보라고 한다', () => {
    previewError = { status: 0, code: 'NETWORK_ERROR', message: '서버에 연결할 수 없습니다.' }
    const html = render()
    expect(html).toContain('원본 파일을 불러오지 못했습니다.')
    expect(html).toContain('잠시 후 다시 열거나')
  })
})
