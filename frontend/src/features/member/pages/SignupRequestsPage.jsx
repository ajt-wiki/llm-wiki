import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Button, ConfirmDialog, DataTable, EmptyState, Pagination, Select, useToast } from '@/components/ui'
import { SIGNUP_STATUS, SIGNUP_STATUS_LABELS } from '@/shared/constants/enums'
import { qk } from '@/shared/api/queryKeys'
import { dayLabel } from '@/shared/lib/dateLabel'
import { approveSignupRequest, fetchSignupRequests, rejectSignupRequest } from '../api'
import MemberSectionTabs from '../components/MemberSectionTabs'
import { PersonName, SignupText } from '../components/MemberUi'
import SignupApproveDialog from '../components/SignupApproveDialog'

const PAGE_SIZE = 20

// 가입 신청. 승인하면서 들어갈 공간을 고른다.
export default function SignupRequestsPage() {
  const [status, setStatus] = useState(SIGNUP_STATUS.PENDING)
  const [page, setPage] = useState(1)
  const [approving, setApproving] = useState(null)
  const [rejecting, setRejecting] = useState(null)
  const queryClient = useQueryClient()
  const toast = useToast()

  const params = { page, size: PAGE_SIZE, status }
  const query = useQuery({ queryKey: qk.signupRequests.list(params), queryFn: () => fetchSignupRequests(params) })

  const action = useMutation({
    mutationFn: ({ userId, type, scopeKeys }) =>
      type === 'approve' ? approveSignupRequest(userId, scopeKeys) : rejectSignupRequest(userId),
    onSuccess: async (_, variables) => {
      setApproving(null)
      setRejecting(null)
      await queryClient.invalidateQueries({ queryKey: qk.signupRequests.all })
      await queryClient.invalidateQueries({ queryKey: qk.users.all })
      await queryClient.invalidateQueries({ queryKey: qk.spaces.all })
      toast.success(`${variables.name} 님의 가입을 ${variables.type === 'approve' ? '승인' : '거부'}했습니다.`)
    },
    onError: (error) => toast.error(error.message ?? '요청을 처리하지 못했습니다.'),
  })

  const columns = [
    {
      key: 'name',
      header: '이름',
      className: 'cell-name py-2',
      render: (request) => <PersonName name={request.name} email={request.email} />,
    },
    { key: 'employeeNo', header: '사번', className: 'tabular-nums', render: (request) => request.employeeNo ?? '없음' },
    { key: 'department', header: '신청 부서', render: (request) => request.department?.name ?? '없음' },
    {
      key: 'requestedAt',
      header: '신청한 날',
      className: 'tabular-nums',
      render: (request) => dayLabel(request.requestedAt),
    },
    {
      key: 'manage',
      header: '처리',
      className: 'py-1.5',
      render: (request) =>
        request.signupStatus === SIGNUP_STATUS.PENDING ? (
          <div className="flex gap-1">
            <Button size="sm" variant="outline" onClick={() => setApproving(request)}>
              승인
            </Button>
            <Button
              size="sm"
              variant="ghost"
              disabled={action.isPending}
              onClick={() => setRejecting(request)}
            >
              거부
            </Button>
          </div>
        ) : (
          <SignupText status={request.signupStatus} />
        ),
    },
  ]

  return (
    <section>
      <MemberSectionTabs />
      <div className="mb-3 flex flex-wrap items-center justify-between gap-x-6 gap-y-3">
        <p className="text-sm text-slate-600">승인하면서 들어갈 공간을 고릅니다. 승인하면 바로 로그인할 수 있습니다.</p>
        <div className="w-40 shrink-0">
          <Select
            aria-label="처리 상태 고르기"
            className="h-9"
            value={status}
            onChange={(event) => {
              setStatus(event.target.value)
              setPage(1)
            }}
            options={Object.values(SIGNUP_STATUS).map((value) => ({ value, label: SIGNUP_STATUS_LABELS[value] }))}
          />
        </div>
      </div>
      <DataTable
        columns={columns}
        rows={query.data?.items ?? []}
        rowKey="userId"
        loading={query.isLoading}
        error={query.error}
        onRetry={query.refetch}
        tableClassName="sm:min-w-[680px]"
        stackOnNarrow
        emptyState={<EmptyState title="가입 신청이 없습니다" />}
      />
      <Pagination page={page} totalPages={query.data?.totalPages ?? 1} onChange={setPage} className="py-4" />
      {approving && (
        <SignupApproveDialog
          request={approving}
          pending={action.isPending}
          onClose={() => setApproving(null)}
          onApprove={(scopeKeys) =>
            action.mutate({ userId: approving.userId, name: approving.name, type: 'approve', scopeKeys })
          }
        />
      )}
      <ConfirmDialog
        open={Boolean(rejecting)}
        onClose={() => setRejecting(null)}
        onConfirm={() => action.mutate({ userId: rejecting.userId, name: rejecting.name, type: 'reject' })}
        title="가입을 거부할까요?"
        description={`${rejecting?.name ?? ''} 님(${rejecting?.email ?? ''})은 로그인할 수 없습니다.`}
        confirmLabel="거부"
        tone="danger"
        loading={action.isPending}
      />
    </section>
  )
}
