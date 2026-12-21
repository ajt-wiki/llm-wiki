import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Button, Modal, Spinner } from '@/components/ui'
import LoadError from '@/components/ui/LoadError'
import SearchField from '@/components/ui/SearchField'
import { ACCOUNT_STATUS, SIGNUP_STATUS, SPACE_ROLES } from '@/shared/constants/enums'
import { qk } from '@/shared/api/queryKeys'
import { loadErrorOf } from '@/shared/lib/loadError'
import { fetchUsers } from '@/features/member/api'

// 공간에 넣을 사람을 찾아 넣는다. 여러 명을 이어서 넣을 수 있게 창을 닫지 않는다.
export default function AddMemberDialog({ spaceName, memberIds, pending, onClose, onAdd }) {
  const [keyword, setKeyword] = useState('')
  const params = {
    page: 1,
    size: 20,
    keyword: keyword || undefined,
    status: ACCOUNT_STATUS.ACTIVE,
    signupStatus: SIGNUP_STATUS.APPROVED,
    sort: 'name,asc',
  }
  const query = useQuery({
    queryKey: qk.users.list(params),
    queryFn: () => fetchUsers(params),
  })
  const { data, isLoading } = query
  const error = loadErrorOf(query)
  const users = data?.items ?? []

  return (
    <Modal open onClose={onClose} title={`「${spaceName}」에 사람 넣기`} size="lg">
      <SearchField label="이름, 이메일, 부서로 찾기" value={keyword} onSearch={setKeyword} />
      <div className="mt-3 max-h-80 overflow-y-auto">
        {isLoading && (
          <div className="flex justify-center py-8">
            <Spinner />
          </div>
        )}
        {error && (
          <LoadError compact error={error} onRetry={query.refetch} title="직원 목록을 불러오지 못했습니다." className="py-8 text-center" />
        )}
        {data && users.length === 0 && (
          <p className="py-8 text-center text-sm text-slate-500">찾는 사람이 없습니다.</p>
        )}
        <ul className="divide-y divide-slate-200">
          {users.map((user) => {
            const joined = memberIds.has(String(user.userId))
            return (
              <li key={user.userId} className="flex items-center justify-between gap-3 py-2.5">
                <div className="min-w-0">
                  <p className="truncate text-sm font-semibold text-slate-900">{user.name}</p>
                  <p className="truncate text-xs text-slate-600">
                    {user.department?.name ?? '부서 없음'}, {user.email}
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
          <p className="py-2 text-center text-xs text-slate-600">
            {data.totalCount}명 중 {users.length}명을 보여 줍니다. 이름으로 찾아 주세요.
          </p>
        )}
      </div>
    </Modal>
  )
}
