// 위키나 원본 문서를 내려받지 못하면 서버가 알려 준 까닭(정리된 파일, 지운 자료 등)을 보여 준다.
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { downloadWikiFile } from '../wikiDownload'

const state = vi.hoisted(() => ({ error: null, toasts: [], buttons: [] }))
vi.mock('../api', async (importOriginal) => ({
  ...(await importOriginal()),
  fetchWikiFile: async () => {
    throw state.error
  },
}))
vi.mock('@/features/document/api', async (importOriginal) => ({
  ...(await importOriginal()),
  fetchDocumentFile: async () => {
    throw state.error
  },
}))
vi.mock('@/features/document/queries', () => ({ useDocument: () => ({ data: undefined, isLoading: false }) }))
vi.mock('@/features/document/preview', () => ({ DocumentPreview: () => null }))
vi.mock('@/hooks/useAuth', () => ({ useAuth: () => ({ managesAnySpace: false }) }))
vi.mock('@/components/ui', async (importOriginal) => {
  const ui = await importOriginal()
  return {
    ...ui,
    useToast: () => ({ error: (text) => state.toasts.push(text) }),
    // 창은 화면 밖(portal)에 그려져 정적으로 그릴 수 없다. 아래 단추까지 그린다.
    Modal: ({ children, footer }) => (
      <div>
        {children}
        {footer}
      </div>
    ),
    Button: (props) => {
      state.buttons.push(props)
      return <ui.Button {...props} />
    },
  }
})

import WikiSourcePreviewModal from './WikiSourcePreviewModal'

const toast = { error: (text) => state.toasts.push(text) }
const GONE = { status: 410, code: 'DOCUMENT_FILE_REMOVED', message: '보관 기간이 지나 파일을 정리한 버전입니다.' }

beforeEach(() => {
  state.toasts = []
  state.buttons = []
})

describe('위키를 내려받지 못했을 때', () => {
  it('서버가 알려 준 까닭을 보여 준다', async () => {
    state.error = { status: 404, code: 'WIKI_NOT_FOUND', message: '지워진 위키입니다.' }
    await downloadWikiFile({ wikiId: '1', title: '휴가 규정' }, toast)
    expect(state.toasts).toEqual(['지워진 위키입니다.'])
  })

  it('권한이 없으면 권한이 없다고, 서버 쪽 문제면 내려받지 못했다고 한다', async () => {
    state.error = { status: 403, message: '접근 권한이 없습니다.' }
    await downloadWikiFile({ wikiId: '1', title: '휴가 규정' }, toast)
    state.error = { status: 500, message: '서버 처리 중 문제가 발생했습니다.' }
    await downloadWikiFile({ wikiId: '1', title: '휴가 규정' }, toast)
    expect(state.toasts).toEqual(['내려받을 권한이 없습니다.', '파일을 내려받지 못했습니다.'])
  })
})

describe('근거 문서를 내려받지 못했을 때', () => {
  it('서버가 알려 준 까닭을 보여 준다', async () => {
    state.error = GONE
    renderToStaticMarkup(
      <MemoryRouter>
        <WikiSourcePreviewModal open evidenceDocument={{ documentId: '7', originalFileName: '취업규칙.pdf' }} onClose={() => {}} />
      </MemoryRouter>,
    )
    await state.buttons.find((props) => props.variant === 'outline').onClick()
    expect(state.toasts).toEqual([GONE.message])
  })
})
