// 담당자 목록을 받지 못하면 고르는 칸이 비어 「담당자를 골라 주세요」만 되풀이된다. 받지 못했다고 알린다.
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'

vi.mock('@tanstack/react-query', async (importOriginal) => ({
  ...(await importOriginal()),
  useQuery: () => ({ data: undefined, isLoading: false, isError: true, error: { status: 500 }, refetch: async () => {} }),
  useMutation: () => ({ mutate: () => {}, isPending: false }),
  useQueryClient: () => ({ invalidateQueries: () => {} }),
}))
vi.mock('@/components/ui', async (importOriginal) => ({
  ...(await importOriginal()),
  // 창은 화면 밖(portal)에 그려져 정적으로 그릴 수 없다. 안에 든 것만 그린다.
  ConfirmDialog: ({ children }) => <div>{children}</div>,
  useToast: () => ({}),
}))
// 떠나기 전에 묻는 것은 데이터 라우터에서만 된다. 여기서는 보지 않는다.
vi.mock('@/components/ui/LeaveGuard', () => ({ default: () => null }))

import CreateInquiryPage from './pages/CreateInquiryPage'
import ChangeAssigneeDialog from './components/ChangeAssigneeDialog'
import HandOverInquiriesDialog from './components/HandOverInquiriesDialog'

const render = (element) => renderToStaticMarkup(<MemoryRouter>{element}</MemoryRouter>)

describe('담당자 목록을 받지 못했을 때', () => {
  it.each([
    ['문의 쓰기', <CreateInquiryPage key="create" />],
    ['담당자 바꾸기', <ChangeAssigneeDialog key="change" inquiry={{ inquiryId: '9', assignee: { assigneeId: '2' } }} onClose={() => {}} />],
    ['문의 넘기기', <HandOverInquiriesDialog key="hand-over" people={[{ userId: '2', name: '김관리' }]} onClose={() => {}} onDone={() => {}} />],
  ])('%s: 고를 사람이 없는 칸으로 두지 않고 다시 받게 한다', (_name, element) => {
    const html = render(element)
    expect(html).toContain('담당자 목록을 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
  })
})
