import { useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { ChevronLeft, UserPlus } from 'lucide-react'
import { Badge, Button, ConfirmDialog, DataTable, EmptyState, Spinner, useToast } from '@/components/ui'
import { ALL_SCOPE_KEY, SPACE_ROLE_LABELS, SPACE_ROLES } from '@/shared/constants/enums'
import { useAuth } from '@/hooks/useAuth'
import { usePutSpaceMember, useRemoveSpaceMember, useSpaceMembers, useSpaces } from '../queries'
import { memberActionsFor } from '../memberActions'
import AddMemberDialog from '../components/AddMemberDialog'

const formatDate = (iso) =>
  iso ? new Date(iso).toLocaleDateString('ko-KR', { dateStyle: 'medium' }) : '-'

// 공간 구성원.
export default function SpaceDetailPage() {
  const { scopeKey } = useParams()
  const navigate = useNavigate()
  const toast = useToast()
  const { user, isSuperAdmin, canManageSpace } = useAuth()
  const { data: spaces, isLoading: spacesLoading } = useSpaces()
  const { data: members = [], isLoading: membersLoading } = useSpaceMembers(scopeKey)
  const [adding, setAdding] = useState(false)
  const [removing, setRemoving] = useState(null)
  const putMutation = usePutSpaceMember()
  const removeMutation = useRemoveSpaceMember()

  const space = spaces?.find((item) => item.scopeKey === scopeKey)
  const isManager = canManageSpace(scopeKey)
  const removingSelf = removing && String(removing.userId) === String(user.userId)
  const onError = (error) => toast.error(error?.message ?? '처리하지 못했습니다. 다시 시도해주세요.')

  if (spacesLoading) {
    return (
      <div className="flex justify-center py-24">
        <Spinner />
      </div>
    )
  }
  if (!space || scopeKey === ALL_SCOPE_KEY) {
    return <EmptyState title="볼 수 없는 공간입니다" description="지워졌거나 들어가 있지 않은 공간입니다." />
  }

  function putMember(member, role, message) {
    putMutation.mutate(
      { scopeKey, userId: member.userId, role },
      { onSuccess: () => toast.success(message), onError },
    )
  }

  function remove() {
    removeMutation.mutate(
      { scopeKey, userId: removing.userId },
      {
        onSuccess: () => {
          toast.success(removingSelf ? '공간에서 나왔습니다.' : `${removing.name} 님을 공간에서 뺐습니다.`)
          if (removingSelf && !isSuperAdmin) navigate('/spaces')
        },
        onError,
        onSettled: () => setRemoving(null),
      },
    )
  }

  const columns = [
    {
      key: 'name',
      header: '이름',
      width: '30%',
      render: (member) => (
        <div className="min-w-0">
          <p className="truncate font-semibold text-slate-800">{member.name}</p>
          <p className="truncate text-xs text-slate-500">{member.email}</p>
        </div>
      ),
    },
    { key: 'department', header: '부서', width: '16%', render: (member) => member.department?.name ?? '-' },
    {
      key: 'role',
      header: '공간 역할',
      width: '14%',
      render: (member) => (
        <Badge tone={member.role === SPACE_ROLES.MANAGER ? 'primary' : 'neutral'}>
          {SPACE_ROLE_LABELS[member.role]}
        </Badge>
      ),
    },
    { key: 'joinedAt', header: '들어온 날', width: '14%', render: (member) => formatDate(member.joinedAt) },
    {
      key: 'actions',
      header: '',
      width: '26%',
      render: (member) => {
        const actions = memberActionsFor(member, { userId: user.userId, isSuperAdmin, isManager })
        const promoted = member.role === SPACE_ROLES.MANAGER
        return (
          <div className="flex justify-center gap-1">
            {actions.canChangeRole && (
              <Button
                size="sm"
                variant="outline"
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
              <Button size="sm" variant="ghost" className="text-rose-600" onClick={() => setRemoving(member)}>
                {actions.canLeave ? '나가기' : '빼기'}
              </Button>
            )}
          </div>
        )
      },
    },
  ]

  return (
    <section className="space-y-4">
      <Link
        to="/spaces"
        className="focus-ring inline-flex items-center gap-1 rounded text-sm font-medium text-slate-500 hover:text-primary-600"
      >
        <ChevronLeft className="size-4" /> 공간
      </Link>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 className="text-lg font-bold text-slate-900">{space.name}</h2>
          <p className="mt-1 text-sm text-slate-500">
            {space.memberCount}명 · 관리자 {space.managerCount}명
          </p>
        </div>
        {(isManager || isSuperAdmin) && (
          <Button onClick={() => setAdding(true)}>
            <UserPlus className="size-4" /> 사람 넣기
          </Button>
        )}
      </div>

      {!space.myRole && (
        <div className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-slate-200 bg-slate-50 px-5 py-4">
          <p className="text-sm leading-6 text-slate-600">
            들어가 있지 않아 이 공간의 자료와 위키는 볼 수 없습니다. 들어가면 활동 기록에 남습니다.
          </p>
          <Button
            variant="outline"
            loading={putMutation.isPending}
            onClick={() => putMember(user, SPACE_ROLES.MEMBER, '공간에 들어왔습니다.')}
          >
            들어가기
          </Button>
        </div>
      )}
      {space.managerCount === 0 && (
        <p className="rounded-xl bg-amber-50 px-5 py-3 text-sm text-amber-800">
          관리자가 없어 올라온 자료를 승인할 사람이 없습니다.
          {isSuperAdmin ? ' 구성원 중에서 관리자를 정해 주세요.' : ' 최고관리자에게 알려 주세요.'}
        </p>
      )}

      <DataTable
        columns={columns}
        rows={members}
        rowKey="userId"
        loading={membersLoading}
        tableClassName="min-w-[760px]"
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
      <ConfirmDialog
        open={Boolean(removing)}
        onClose={() => setRemoving(null)}
        onConfirm={remove}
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
