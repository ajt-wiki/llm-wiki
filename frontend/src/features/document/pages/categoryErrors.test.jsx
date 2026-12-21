// 카테고리를 추가하거나 지우지 못하면 서버가 알려 준 까닭을 그대로 보여 준다.
// 예전에는 「추가하지 못했습니다」만 떠서 50자를 넘겼는지, 권한이 없는지 알 수 없었다.
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { categoryErrorText } from '../categoryErrorText'

const state = vi.hoisted(() => ({ error: null, onAdd: null, toasts: [] }))
vi.mock('@/components/ui/toast/useToast', () => ({
  useToast: () => ({ error: (text) => state.toasts.push(text), success: () => {} }),
}))
vi.mock('@/components/ui/AddNameForm', () => ({
  default: ({ onAdd }) => {
    state.onAdd = onAdd
    return null
  },
}))
vi.mock('@/features/space/queries', () => ({
  useManagedSpaces: () => ({ data: [{ scopeKey: 'S-hr', name: '인사 규정' }] }),
}))
vi.mock('../queries', () => {
  const failing = () => ({ mutate: (_variables, options) => options?.onError?.(state.error), isPending: false })
  return {
    useAllDocumentCategories: () => ({ isLoading: false, data: [] }),
    useCreateDocumentCategory: failing,
    useDeleteDocumentCategory: failing,
    useUpdateDocumentCategory: failing,
  }
})

import DocumentCategoryPage from './DocumentCategoryPage'

const add = () => {
  renderToStaticMarkup(
    <MemoryRouter>
      <DocumentCategoryPage />
    </MemoryRouter>,
  )
  state.onAdd('새 카테고리', () => {})
  return state.toasts.at(-1)
}

beforeEach(() => {
  state.toasts = []
})

describe('카테고리를 추가하지 못했을 때', () => {
  it('서버가 알려 준 까닭을 보여 준다', () => {
    state.error = { status: 400, code: 'INVALID_REQUEST', message: '카테고리명은 50자 이하로 입력해주세요.' }
    expect(add()).toBe('카테고리명은 50자 이하로 입력해주세요.')
  })

  it('「관리자 지시」처럼 쓸 수 없는 이름이면 같은 이름이 있다고 하지 않는다', () => {
    state.error = { status: 409, code: 'DOCUMENT_CATEGORY_RESERVED', message: '「관리자 지시」 카테고리는 바꾸거나 지울 수 없습니다.' }
    expect(add()).toBe('「관리자 지시」 카테고리는 바꾸거나 지울 수 없습니다.')
  })

  it('같은 이름이 있으면 그렇다고 알린다', () => {
    state.error = { status: 409, code: 'DOCUMENT_CATEGORY_NAME_DUPLICATED', message: '이미 존재하는 문서 카테고리명입니다.' }
    expect(add()).toBe('같은 이름의 카테고리가 이미 있습니다.')
  })
})

describe('카테고리 오류 문장', () => {
  it('까닭을 모르면 그 일을 하지 못했다고만 한다', () => {
    expect(categoryErrorText({ status: 0 }, '카테고리를 지우지 못했습니다.')).toBe('카테고리를 지우지 못했습니다.')
    expect(categoryErrorText({ status: 403, message: '이 공간을 관리할 권한이 없습니다.' }, '저장하지 못했습니다.')).toBe(
      '이 공간을 관리할 권한이 없습니다.',
    )
  })
})
