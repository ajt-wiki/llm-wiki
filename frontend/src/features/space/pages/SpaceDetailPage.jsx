import { useState } from 'react'
import { useNavigate, useParams } from 'react-router-dom'
import { UserPlus } from 'lucide-react'
import SectionBar, { BackLink } from '@/components/layout/SectionBar'
import { Button, ConfirmDialog, DataTable, EmptyState, Spinner, useToast } from '@/components/ui'
import LoadError from '@/components/ui/LoadError'
import { SpaceTab } from '@/components/ui/SpaceName'
import StateText from '@/components/ui/StateText'
import {
  ACCOUNT_STATUS,
  ACCOUNT_STATUS_LABELS,
  ALL_SCOPE_KEY,
  SPACE_ROLE_LABELS,
  SPACE_ROLES,
} from '@/shared/constants/enums'
import { useAuth } from '@/hooks/useAuth'
import { dayLabel } from '@/shared/lib/dateLabel'
import {
  useApproveJoinRequest,
  useDeleteSpace,
  useJoinRequests,
  usePutSpaceMember,
  useRejectJoinRequest,
  useRemoveSpaceMember,
  useRenameSpace,
  useSetSpaceHidden,
  useSpaceMembers,
  useSpaces,
} from '../queries'
import { memberActionsFor } from '../memberActions'
import HandOverInquiriesDialog from '@/features/inquiry/components/HandOverInquiriesDialog'
import { blockedAssignees } from '@/features/inquiry/handOver'
import AddMemberDialog from '../components/AddMemberDialog'
import DeleteSpaceDialog from '../components/DeleteSpaceDialog'
import SpaceNameDialog from '../components/SpaceNameDialog'

const NO_REQUESTS = []

// 공간 구성원. 공간 이름을 바꾸거나 공간을 지우고, 들어가기 요청을 처리하는 것도 여기서 한다.
export default function SpaceDetailPage() {
  const { scopeKey } = useParams()
  const navigate = useNavigate()
  const toast = useToast()
  const { user, isSuperAdmin, canManageSpace } = useAuth()
  const spacesQuery = useSpaces()
  const { data: spaces, isLoading: spacesLoading } = spacesQuery
  const membersQuery = useSpaceMembers(scopeKey)
  const { data: members = [], isLoading: membersLoading } = membersQuery
  // 들어가기 요청은 그 공간의 관리자와 최고관리자가 처리한다.
  const decides = isSuperAdmin || canManageSpace(scopeKey)
  const requestsQuery = useJoinRequests(scopeKey, { enabled: decides })
  const { data: requests = NO_REQUESTS } = requestsQuery
  // 불러오지 못했으면 요청 자리를 없애지 않는다. 메뉴 숫자는 요청이 있다고 하는데 화면에서 사라지면 처리할 길이 없다.
  const requestsFailed = decides && requestsQuery.isError && !requestsQuery.data
  const [adding, setAdding] = useState(false)
  const [rejecting, setRejecting] = useState(null)
  const [removing, setRemoving] = useState(null)
  const [renaming, setRenaming] = useState(false)
  const [deleting, setDeleting] = useState(false)
  // 답하지 않은 문의를 맡은 사람이라 막혔으면 그 문의를 넘긴 뒤 하려던 일을 이어서 한다. { people, retry, keepOutIds }
  const [handOver, setHandOver] = useState(null)
  const putMutation = usePutSpaceMember()
  const removeMutation = useRemoveSpaceMember()
  const renameMutation = useRenameSpace()
  const deleteMutation = useDeleteSpace()
  const approveMutation = useApproveJoinRequest()
  const rejectMutation = useRejectJoinRequest()
  const hiddenMutation = useSetSpaceHidden()

  const space = spaces?.find((item) => item.scopeKey === scopeKey)
  const isManager = canManageSpace(scopeKey)
  const removingSelf = removing && String(removing.userId) === String(user.userId)
  const onError = (error) => toast.error(error?.message ?? '처리하지 못했습니다. 다시 시도해주세요.')
  // 문의는 맡은 본인이나 최고관리자만 넘길 수 있다. 그 밖에는 서버가 알려 주는 대로 안내만 한다.
  // 넘길 사람은 서버가 막힌 까닭으로 알려 준 사람들이다(없으면 하려던 일의 대상).
  const failWith = (target, retry) => (error) => {
    const people = blockedAssignees(error, [target])
    const canHandOver = isSuperAdmin || people.every((person) => String(person.userId) === String(user.userId))
    if (people.length > 0 && canHandOver) setHandOver({ people, retry })
    else onError(error)
  }

  // 지운 직후에는 목록에서 먼저 사라진다. 목록으로 돌아가기 전에 「볼 수 없는 공간」이 스치지 않게 한다.
  const deleted = !space && (deleteMutation.isPending || deleteMutation.isSuccess)
  if (spacesLoading || deleted) {
    return (
      <div className="flex justify-center py-24">
        <Spinner />
      </div>
    )
  }
  // 공간 목록을 받지 못했으면 이 공간이 있는지 모른다. 「볼 수 없는 공간」이라고 하지 않는다.
  if (!spaces && spacesQuery.isError) {
    return (
      <LoadError
        error={spacesQuery.error}
        onRetry={spacesQuery.refetch}
        title="공간을 불러오지 못했습니다."
        backTo="/spaces"
        backLabel="공간 목록으로"
      />
    )
  }
  if (!space || scopeKey === ALL_SCOPE_KEY) {
    return <EmptyState title="볼 수 없는 공간입니다" description="지워졌거나 들어가 있지 않은 공간입니다." />
  }

  function putMember(member, role, message) {
    putMutation.mutate(
      { scopeKey, userId: member.userId, role },
      { onSuccess: () => toast.success(message), onError: failWith(member, () => putMember(member, role, message)) },
    )
  }

  function remove(member = removing) {
    const self = String(member.userId) === String(user.userId)
    removeMutation.mutate(
      { scopeKey, userId: member.userId },
      {
        onSuccess: () => {
          toast.success(self ? '공간에서 나왔습니다.' : `${member.name} 님을 공간에서 뺐습니다.`)
          if (self && !isSuperAdmin) navigate('/spaces')
        },
        onError: failWith(member, () => remove(member)),
        onSettled: () => setRemoving(null),
      },
    )
  }

  function approve(request) {
    approveMutation.mutate(request.requestId, {
      onSuccess: () => toast.success(`${request.name} 님을 구성원으로 넣었습니다.`),
      onError,
    })
  }

  function reject(request = rejecting) {
    rejectMutation.mutate(request.requestId, {
      onSuccess: () => toast.success(`${request.name} 님의 요청을 거절했습니다.`),
      onError,
      onSettled: () => setRejecting(null),
    })
  }

  function setHidden(hidden) {
    hiddenMutation.mutate(
      { scopeKey, hidden },
      {
        onSuccess: () =>
          toast.success(hidden ? '다른 직원의 「공간 찾기」에 나오지 않습니다.' : '다른 직원의 「공간 찾기」에 나옵니다.'),
        onError,
      },
    )
  }

  function rename(name) {
    renameMutation.mutate(
      { scopeKey, name },
      {
        onSuccess: () => {
          setRenaming(false)
          toast.success('공간 이름을 바꿨습니다.')
        },
        onError,
      },
    )
  }

  function deleteSpace() {
    deleteMutation.mutate(scopeKey, {
      onSuccess: () => {
        toast.success('공간을 지웠습니다.')
        navigate('/spaces')
      },
      onError: (error) => {
        // 공간이 사라지면 문의를 맡을 수 없게 되는 사람을 서버가 모두 알려 준다. 그 사람들의 문의만 넘긴다.
        // 이 공간의 관리자에게 넘기면 다시 막힐 수 있어 넘겨받을 사람에서 뺀다.
        const people = blockedAssignees(error)
        if (people.length === 0) return onError(error)
        const keepOutIds = members.filter((member) => member.role === SPACE_ROLES.MANAGER).map((member) => member.userId)
        setDeleting(false)
        setHandOver({ people, retry: deleteSpace, keepOutIds })
      },
    })
  }

  const columns = [
    {
      key: 'name',
      header: '이름',
      className: 'cell-name py-2',
      render: (member) => (
        <>
          <p className="flex min-w-0 items-center gap-2">
            <span className="truncate font-semibold text-slate-900">{member.name}</span>
            {/* 막힌 계정은 로그인하지 못해 관리자여도 자료를 승인하지 못한다. 관리자 수에도 세지 않는다. */}
            {member.accountStatus === ACCOUNT_STATUS.INACTIVE && (
              <StateText tone="danger" title="로그인할 수 없는 계정입니다">
                {ACCOUNT_STATUS_LABELS[ACCOUNT_STATUS.INACTIVE]}
              </StateText>
            )}
          </p>
          <p className="truncate text-xs text-slate-500">{member.email}</p>
        </>
      ),
    },
    { key: 'department', header: '부서', render: (member) => member.department?.name ?? '없음' },
    {
      key: 'role',
      header: '공간 역할',
      render: (member) => (
        <span className={member.role === SPACE_ROLES.MANAGER ? 'font-semibold text-slate-900' : undefined}>
          {SPACE_ROLE_LABELS[member.role]}
        </span>
      ),
    },
    { key: 'joinedAt', header: '들어온 날', className: 'tabular-nums', render: (member) => dayLabel(member.joinedAt) },
    {
      key: 'actions',
      header: '',
      className: 'py-1.5',
      render: (member) => {
        const actions = memberActionsFor(member, { userId: user.userId, isSuperAdmin, isManager })
        const promoted = member.role === SPACE_ROLES.MANAGER
        return (
          <div className="ml-auto grid w-max grid-cols-[6.5rem_4rem] gap-1">
            {actions.canChangeRole && (
              <Button
                size="sm"
                variant="ghost"
                disabled={putMutation.isPending}
                onClick={() =>
                  promoted
                    ? putMember(member, SPACE_ROLES.MEMBER, `${member.name} 님을 구성원으로 바꿨습니다.`)
                    : putMember(member, SPACE_ROLES.MANAGER, `${member.name} 님이 공간 관리자가 되었습니다.`)
                }
              >
                {promoted ? '관리자 해제' : '관리자로 지정'}
              </Button>
            )}
            {(actions.canLeave || actions.canRemove) && (
              <Button size="sm" variant="ghost" className="col-start-2" onClick={() => setRemoving(member)}>
                {actions.canLeave ? '나가기' : '빼기'}
              </Button>
            )}
          </div>
        )
      },
    },
  ]

  const requestColumns = [
    {
      key: 'name',
      header: '이름',
      className: 'cell-name py-2',
      render: (request) => (
        <>
          <p className="truncate font-semibold text-slate-900">{request.name}</p>
          <p className="truncate text-xs text-slate-500">{request.email}</p>
        </>
      ),
    },
    { key: 'department', header: '부서', render: (request) => request.department?.name ?? '없음' },
    {
      key: 'reason',
      header: '남긴 말',
      className: 'whitespace-normal break-keep',
      render: (request) => request.reason ?? <span className="text-slate-500">없음</span>,
    },
    { key: 'requestedAt', header: '요청한 날', className: 'tabular-nums', render: (request) => dayLabel(request.requestedAt) },
    {
      key: 'actions',
      header: '',
      className: 'py-1.5',
      render: (request) => (
        <div className="ml-auto flex w-max gap-1">
          <Button size="sm" variant="outline" disabled={approveMutation.isPending} onClick={() => approve(request)}>
            승인
          </Button>
          <Button size="sm" variant="ghost" onClick={() => setRejecting(request)}>
            거절
          </Button>
        </div>
      ),
    },
  ]
  const showRequests = decides && (requests.length > 0 || requestsFailed)

  return (
    <section>
      <SectionBar>
        <BackLink to="/spaces">공간</BackLink>
        {isSuperAdmin && (
          <div className="-mr-3 ml-auto flex">
            <Button size="sm" variant="ghost" onClick={() => setRenaming(true)}>
              이름 바꾸기
            </Button>
            <Button size="sm" variant="ghost" onClick={() => setDeleting(true)}>
              공간 지우기
            </Button>
          </div>
        )}
      </SectionBar>
      <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 className="flex items-center gap-2.5 text-xl font-bold tracking-tight text-slate-900">
            <SpaceTab scopeKey={space.scopeKey} className="h-[18px] w-3" />
            {space.name}
          </h2>
          <p className="mt-1 text-sm text-slate-600">
            {space.memberCount}명이 보고 관리자 {space.managerCount}명이 승인합니다
          </p>
        </div>
        {(isManager || isSuperAdmin) && (
          <Button className="h-9 font-semibold" onClick={() => setAdding(true)}>
            <UserPlus className="size-4" /> 사람 넣기
          </Button>
        )}
      </div>

      {!space.myRole && (
        <div className="mb-4 flex flex-wrap items-center justify-between gap-3 border-y border-slate-200 py-3">
          <p className="text-sm text-slate-600">
            들어가 있지 않아 이 공간의 자료와 위키는 볼 수 없습니다. 들어가면 활동 기록에 남습니다.
          </p>
          <Button
            size="sm"
            variant="outline"
            loading={putMutation.isPending}
            onClick={() => putMember(user, SPACE_ROLES.MEMBER, '공간에 들어왔습니다.')}
          >
            들어가기
          </Button>
        </div>
      )}
      {space.managerCount === 0 && (
        <StateText tone="warning" className="mb-4 items-start whitespace-normal">
          관리자가 없어 올라온 자료를 승인할 사람이 없습니다.
          {isSuperAdmin ? ' 구성원 중에서 관리자를 정해 주세요.' : ' 최고관리자에게 알려 주세요.'}
        </StateText>
      )}
      {decides && (
        <label className="mb-4 flex w-fit cursor-pointer items-start gap-2">
          <input
            type="checkbox"
            className="mt-0.5 size-4 shrink-0 accent-primary-600"
            checked={Boolean(space.hidden)}
            disabled={hiddenMutation.isPending}
            onChange={(event) => setHidden(event.target.checked)}
          />
          <span>
            <span className="block text-sm font-medium text-slate-900">다른 직원에게 보이지 않기</span>
            <span className="block text-xs leading-5 break-keep text-slate-600">
              켜면 들어가 있지 않은 직원의 「공간 찾기」에 나오지 않습니다.
            </span>
          </span>
        </label>
      )}

      {showRequests && (
        <div className="mb-6">
          <h3 className="text-base font-bold text-slate-900">
            들어가기 요청{requestsFailed ? '' : ` ${requests.length}건`}
          </h3>
          {requestsFailed ? (
            <LoadError
              compact
              className="mt-1"
              error={requestsQuery.error}
              onRetry={requestsQuery.refetch}
              title="들어가기 요청을 불러오지 못했습니다."
            />
          ) : (
            <>
              <p className="mt-0.5 mb-3 text-sm text-slate-600">승인하면 구성원으로 들어옵니다.</p>
              <DataTable columns={requestColumns} rows={requests} rowKey="requestId" tableClassName="sm:min-w-[700px]" stackOnNarrow />
            </>
          )}
        </div>
      )}
      {showRequests && <h3 className="mb-3 text-base font-bold text-slate-900">구성원 {members.length}명</h3>}

      <DataTable
        columns={columns}
        rows={members}
        rowKey="userId"
        loading={membersLoading}
        error={membersQuery.error}
        onRetry={membersQuery.refetch}
        tableClassName="sm:min-w-[700px]"
        stackOnNarrow
        emptyState={<EmptyState title="아직 들어온 사람이 없습니다" />}
      />

      {adding && (
        <AddMemberDialog
          spaceName={space.name}
          memberIds={new Set(members.map((member) => String(member.userId)))}
          pending={putMutation.isPending}
          onClose={() => setAdding(false)}
          onAdd={(person, role) => putMember(person, role, `${person.name} 님을 넣었습니다.`)}
        />
      )}
      {renaming && (
        <SpaceNameDialog
          title="공간 이름 바꾸기"
          initialName={space.name}
          confirmLabel="바꾸기"
          pending={renameMutation.isPending}
          onClose={() => setRenaming(false)}
          onConfirm={rename}
        />
      )}
      {deleting && (
        <DeleteSpaceDialog
          space={space}
          pending={deleteMutation.isPending}
          onClose={() => setDeleting(false)}
          onConfirm={deleteSpace}
        />
      )}
      {handOver && (
        <HandOverInquiriesDialog
          people={handOver.people}
          keepOutIds={handOver.keepOutIds}
          onClose={() => setHandOver(null)}
          onDone={() => {
            setHandOver(null)
            handOver.retry()
          }}
        />
      )}
      <ConfirmDialog
        open={Boolean(rejecting)}
        onClose={() => setRejecting(null)}
        onConfirm={() => reject()}
        title={`${rejecting?.name} 님의 요청을 거절할까요?`}
        description="거절하면 요청한 사람의 「공간 찾기」에 알리고, 그 사람은 다시 요청할 수 있습니다."
        confirmLabel="거절"
        tone="danger"
        loading={rejectMutation.isPending}
      />
      <ConfirmDialog
        open={Boolean(removing)}
        onClose={() => setRemoving(null)}
        onConfirm={() => remove()}
        title={removingSelf ? '이 공간에서 나갈까요?' : `${removing?.name} 님을 뺄까요?`}
        description={
          removingSelf
            ? '나가면 이 공간의 자료와 위키를 볼 수 없습니다.'
            : '빼면 이 공간의 자료와 위키를 볼 수 없습니다. 올린 자료는 공간에 남습니다.'
        }
        confirmLabel={removingSelf ? '나가기' : '빼기'}
        tone="danger"
        loading={removeMutation.isPending}
      />
    </section>
  )
}
