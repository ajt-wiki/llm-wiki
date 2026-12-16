import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Button, Modal, SearchBar, Spinner } from '@/components/ui'
import { ACCOUNT_STATUS, SIGNUP_STATUS, SPACE_ROLES } from '@/shared/constants/enums'
import { qk } from '@/shared/api/queryKeys'
import { fetchUsers } from '@/features/member/api'

// 공간에 넣을 사람을 찾아 넣는다. 여러 명을 이어서 넣을 수 있게 창을 닫지 않는다.
export default function AddMemberDialog({ spaceName, memberIds, pending, onClose, onAdd }) {
  const [keywordInput, setKeywordInput] = useState('')
  const [keyword, setKeyword] = useState('')
  const params = {
    page: 1,
    size: 20,
    keyword: keyword || undefined,
    status: ACCOUNT_STATUS.ACTIVE,
    signupStatus: SIGNUP_STATUS.APPROVED,
    sort: 'name,asc',
  }
  const { data, isLoading, isError } = useQuery({
    queryKey: qk.users.list(params),
    queryFn: () => fetchUsers(params),
  })
  const users = data?.items ?? []

  return (
    <Modal open onClose={onClose} title={`「${spaceName}」에 사람 넣기`} size="lg">
      <SearchBar
        value={keywordInput}
        onChange={setKeywordInput}
        onSearch={setKeyword}
        placeholder="이름·이메일·부서로 찾기"
      />
      <div className="mt-3 max-h-80 overflow-y-auto">
        {isLoading && (
          <div className="flex justify-center py-8">
            <Spinner />
          </div>
        )}
        {isError && <p className="py-8 text-center text-sm text-slate-500">직원 목록을 불러오지 못했습니다.</p>}
        {data && users.length === 0 && (
          <p className="py-8 text-center text-sm text-slate-500">찾는 사람이 없습니다.</p>
        )}
        <ul className="divide-y divide-slate-100">
          {users.map((user) => {
            const joined = memberIds.has(String(user.userId))
            return (
              <li key={user.userId} className="flex items-center justify-between gap-3 py-2.5">
                <div className="min-w-0">
                  <p className="truncate text-sm font-semibold text-slate-800">{user.name}</p>
                  <p className="truncate text-xs text-slate-500">
                    {user.department?.name ?? '부서 미지정'} · {user.email}
                  </p>
                </div>
                <Button
                  size="sm"
                  variant="outline"
                  disabled={joined || pending}
                  onClick={() => onAdd(user, SPACE_ROLES.MEMBER)}
                >
                  {joined ? '들어가 있음' : '넣기'}
                </Button>
              </li>
            )
          })}
        </ul>
        {data && data.totalCount > users.length && (
          <p className="py-2 text-center text-xs text-slate-400">
            {data.totalCount}명 중 {users.length}명을 보여 줍니다. 이름으로 찾아 주세요.
          </p>
        )}
      </div>
    </Modal>
  )
}
