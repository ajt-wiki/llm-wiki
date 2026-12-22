import { useState } from 'react'
import { Link } from 'react-router-dom'
import { Button, ConfirmDialog, DataTable, EmptyState, useToast } from '@/components/ui'
import SpaceName from '@/components/ui/SpaceName'
import StateText from '@/components/ui/StateText'
import { useAuth } from '@/hooks/useAuth'
import { SPACE_ROLES } from '@/shared/constants/enums'
import { useSeeJoinRequestResults } from '@/features/notice/useNotices'
import { useCancelJoinRequest, useCompanySpaces, usePutSpaceMember, useRequestJoin } from '../queries'
import JoinRequestDialog from '../components/JoinRequestDialog'
import SpaceSectionTabs from '../components/SpaceSectionTabs'

const NO_ITEMS = []

// 「공간 찾기」. 회사의 공간을 이름, 관리자, 인원과 내 상태만으로 보여 주고 들어가기를 요청한다.
// 자료와 위키, 구성원 명단은 들어가야 보인다.
export default function SpaceFinderPage() {
  const toast = useToast()
  const { user, isSuperAdmin } = useAuth()
  const spacesQuery = useCompanySpaces()
  const { data: spaces = NO_ITEMS, isLoading } = spacesQuery
  const [asking, setAsking] = useState(null)
  const [cancelling, setCancelling] = useState(null)
  const requestMutation = useRequestJoin()
  const cancelMutation = useCancelJoinRequest()
  const enterMutation = usePutSpaceMember()
  useSeeJoinRequestResults(spacesQuery)

  const onError = (error) => toast.error(error?.message ?? '처리하지 못했습니다. 다시 시도해주세요.')

  function request(reason) {
    requestMutation.mutate(
      { scopeKey: asking.scopeKey, reason },
      {
        onSuccess: () => {
          toast.success(`${asking.name}에 들어가기를 요청했습니다.`)
          setAsking(null)
        },
        onError,
      },
    )
  }

  function cancel() {
    cancelMutation.mutate(cancelling.myRequest.requestId, {
      onSuccess: () => toast.success('요청을 취소했습니다.'),
      onError,
      onSettled: () => setCancelling(null),
    })
  }

  // 최고관리자는 요청할 필요 없이 바로 들어간다. 들어간 일은 활동 기록에 남는다.
  function enter(space) {
    enterMutation.mutate(
      { scopeKey: space.scopeKey, userId: user.userId, role: SPACE_ROLES.MEMBER },
      { onSuccess: () => toast.success(`${space.name}에 들어왔습니다.`), onError },
    )
  }

  const columns = [
    {
      key: 'name',
      header: '공간',
      className: 'cell-name',
      render: (space) =>
        space.myStatus === 'member' || isSuperAdmin ? (
          <Link
            to={`/spaces/${space.scopeKey}`}
            data-row-link
            className="focus-ring inline-flex max-w-full rounded-sm font-semibold text-slate-900 hover:text-primary-700 hover:underline"
          >
            <SpaceName scopeKey={space.scopeKey} name={space.name} />
          </Link>
        ) : (
          <SpaceName scopeKey={space.scopeKey} name={space.name} className="font-semibold text-slate-900" />
        ),
    },
    {
      key: 'managers',
      header: '관리자',
      render: (space) =>
        space.managers.length > 0 ? (
          space.managers.map((manager) => manager.name).join(', ')
        ) : (
          <span className="text-slate-500">없음 · 최고관리자가 처리</span>
        ),
    },
    { key: 'members', header: '인원', className: 'tabular-nums', render: (space) => `${space.memberCount}명` },
    { key: 'status', header: '내 상태', render: (space) => <MyStatus space={space} /> },
    {
      key: 'actions',
      header: '',
      className: 'py-1.5 text-right',
      render: (space) => {
        if (space.myStatus === 'member') return null
        if (isSuperAdmin) {
          return (
            <Button size="sm" variant="outline" disabled={enterMutation.isPending} onClick={() => enter(space)}>
              들어가기
            </Button>
          )
        }
        if (space.myStatus === 'pending') {
          return (
            <Button size="sm" variant="ghost" onClick={() => setCancelling(space)}>
              요청 취소
            </Button>
          )
        }
        if (!space.canRequest) return null
        return (
          <Button size="sm" variant="outline" onClick={() => setAsking(space)}>
            {space.myStatus === 'rejected' ? '다시 요청' : '들어가기 요청'}
          </Button>
        )
      },
    },
  ]

  return (
    <section>
      <SpaceSectionTabs />
      <p className="mb-4 text-sm leading-6 break-keep text-slate-600">
        관리자가 승인하면 그 공간의 자료와 위키를 볼 수 있습니다.
      </p>
      <DataTable
        columns={columns}
        rows={spaces}
        rowKey="scopeKey"
        loading={isLoading}
        error={spacesQuery.error}
        onRetry={spacesQuery.refetch}
        tableClassName="sm:min-w-[700px]"
        stackOnNarrow
        emptyState={<EmptyState title="아직 찾을 수 있는 공간이 없습니다" />}
      />

      {asking && (
        <JoinRequestDialog
          space={asking}
          pending={requestMutation.isPending}
          onClose={() => setAsking(null)}
          onConfirm={request}
        />
      )}
      <ConfirmDialog
        open={Boolean(cancelling)}
        onClose={() => setCancelling(null)}
        onConfirm={cancel}
        title={`${cancelling?.name} 들어가기 요청을 취소할까요?`}
        description="취소하면 관리자의 목록에서 사라집니다."
        confirmLabel="요청 취소"
        tone="danger"
        loading={cancelMutation.isPending}
      />
    </section>
  )
}

function MyStatus({ space }) {
  const decider = space.myRequest?.decidedByName
  if (space.myStatus === 'member') {
    return (
      <>
        <StateText tone="success">들어가 있음</StateText>
        {space.myRequest?.status === 'approved' && decider && (
          <p className="mt-0.5 text-xs text-slate-500">{decider} 님이 승인</p>
        )}
      </>
    )
  }
  if (space.myStatus === 'pending') return <StateText tone="warning">요청함 · 답을 기다리는 중</StateText>
  if (space.myStatus === 'rejected') {
    return (
      <>
        <StateText tone="danger">거절됨</StateText>
        {decider && <p className="mt-0.5 text-xs text-slate-500">{decider} 님</p>}
      </>
    )
  }
  return <span className="text-slate-500">들어가 있지 않음</span>
}
