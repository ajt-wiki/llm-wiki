import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { DataTable, EmptyState, Pagination, Select } from '@/components/ui'
import SpaceName from '@/components/ui/SpaceName'
import { qk } from '@/shared/api/queryKeys'
import { useAuth } from '@/hooks/useAuth'
import { dayTimeLabel } from '@/shared/lib/dateLabel'
import { useManagedSpaces, useSpaces } from '@/features/space/queries'
import { fetchActivityLogs } from '../api'
import { ACTIVITY_LABELS } from '../activityLabels'

const PAGE_SIZE = 30

// 반려 이유와 합친 파일 이름은 잘리면 뜻을 알 수 없어 줄을 바꿔 모두 보여 준다.
const wrapped = (text) => <p className="leading-5 break-keep whitespace-normal">{text}</p>

const COLUMNS = [
  {
    key: 'createdAt',
    header: '언제',
    className: 'whitespace-nowrap tabular-nums',
    render: (log) => dayTimeLabel(log.createdAt),
  },
  { key: 'actorName', header: '누가' },
  {
    key: 'action',
    header: '한 일',
    // 휴대폰에서는 날짜보다 무엇을 했는지가 줄을 알아보기 쉽다.
    narrowTitle: true,
    render: (log) => (
      <span className="font-semibold text-slate-900">{ACTIVITY_LABELS[log.action] ?? log.action}</span>
    ),
  },
  {
    key: 'spaceName',
    header: '공간',
    render: (log) => log.spaceName && <SpaceName scopeKey={log.scopeKey} name={log.spaceName} className="max-w-36" />,
  },
  { key: 'target', header: '대상', className: 'w-1/2', render: (log) => wrapped(log.target) },
  { key: 'detail', header: '설명', className: 'w-1/2', render: (log) => wrapped(log.detail) },
]

// 권한을 바꾸거나 자료를 승인·삭제한 기록. 지우거나 고칠 수 없다.
export default function ActivityLogPage() {
  const { isSuperAdmin } = useAuth()
  const { data: allSpaces = [] } = useSpaces()
  const { data: managedSpaces } = useManagedSpaces()
  const spaces = isSuperAdmin ? allSpaces : managedSpaces
  const [scopeKey, setScopeKey] = useState('')
  const [page, setPage] = useState(1)
  const params = { page, size: PAGE_SIZE, scopeKey: scopeKey || undefined }
  const { data, isLoading, error, refetch } = useQuery({
    queryKey: qk.activityLogs.list(params),
    queryFn: () => fetchActivityLogs(params),
    // 방금 한 일이 바로 보여야 한다.
    staleTime: 0,
  })

  return (
    <section>
      <div className="mb-3 flex flex-wrap items-center justify-between gap-x-6 gap-y-3">
        <p className="min-w-0 flex-[1_1_20rem] text-sm leading-6 break-keep text-slate-600">
          사람을 넣고 빼거나 자료를 승인하고 지운 기록입니다.
          {isSuperAdmin && ' 들어가 있지 않은 공간은 사람과 권한 기록만 보입니다.'}
        </p>
        <div className="w-48 shrink-0">
          <Select
            aria-label="공간 고르기"
            className="h-9"
            value={scopeKey}
            onChange={(event) => {
              setScopeKey(event.target.value)
              setPage(1)
            }}
            options={[
              { value: '', label: '모든 기록' },
              ...spaces.map((space) => ({ value: space.scopeKey, label: space.name })),
            ]}
          />
        </div>
      </div>
      <DataTable
        columns={COLUMNS}
        rows={data?.items ?? []}
        rowKey="activityId"
        loading={isLoading}
        error={error}
        onRetry={refetch}
        tableClassName="sm:min-w-[900px]"
        stackOnNarrow
        emptyState={<EmptyState title="아직 기록이 없습니다" />}
      />
      <Pagination
        page={page}
        totalPages={Math.ceil((data?.totalCount ?? 0) / PAGE_SIZE)}
        onChange={setPage}
        className="py-4"
      />
    </section>
  )
}
