import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { DataTable, EmptyState, Pagination, Select } from '@/components/ui'
import { qk } from '@/shared/api/queryKeys'
import { useAuth } from '@/hooks/useAuth'
import { useManagedSpaces, useSpaces } from '@/features/space/queries'
import { fetchActivityLogs } from '../api'
import { ACTIVITY_LABELS } from '../activityLabels'

const PAGE_SIZE = 30

const formatDateTime = (iso) =>
  new Date(iso).toLocaleString('ko-KR', {
    year: '2-digit',
    month: 'numeric',
    day: 'numeric',
    hour: 'numeric',
    minute: '2-digit',
  })

// 반려 이유와 합친 파일 이름은 잘리면 뜻을 알 수 없어 줄을 바꿔 모두 보여 준다.
const wrapped = (text) => <p className="text-left leading-5 break-keep whitespace-normal">{text ?? '-'}</p>

const COLUMNS = [
  { key: 'createdAt', header: '언제', width: '19%', render: (log) => formatDateTime(log.createdAt) },
  { key: 'actorName', header: '누가', width: '13%' },
  { key: 'action', header: '한 일', width: '16%', render: (log) => ACTIVITY_LABELS[log.action] ?? log.action },
  { key: 'target', header: '대상', width: '20%', render: (log) => wrapped(log.target) },
  { key: 'spaceName', header: '공간', width: '12%', render: (log) => log.spaceName ?? '-' },
  { key: 'detail', header: '설명', width: '20%', render: (log) => wrapped(log.detail) },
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
  const { data, isLoading } = useQuery({
    queryKey: qk.activityLogs.list(params),
    queryFn: () => fetchActivityLogs(params),
    // 방금 한 일이 바로 보여야 한다.
    staleTime: 0,
  })

  return (
    <section className="space-y-4">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <p className="text-sm leading-6 text-slate-500">
          누가 사람을 넣고 빼고, 자료를 승인하거나 지웠는지 남는 기록입니다.
          {isSuperAdmin && (
            <>
              <br />
              들어가 있지 않은 공간은 사람과 권한 기록만 보입니다.
            </>
          )}
        </p>
        <Select
          aria-label="공간별로 보기"
          className="w-56"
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
      <DataTable
        columns={COLUMNS}
        rows={data?.items ?? []}
        rowKey="activityId"
        loading={isLoading}
        tableClassName="min-w-[900px]"
        emptyState={<EmptyState title="아직 기록이 없습니다" />}
      />
      <Pagination page={page} totalPages={Math.ceil((data?.totalCount ?? 0) / PAGE_SIZE)} onChange={setPage} />
    </section>
  )
}
