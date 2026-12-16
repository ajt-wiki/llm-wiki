import { useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { Plus } from 'lucide-react'
import { Badge, Button, Card, Input, Modal, Spinner, useToast } from '@/components/ui'
import { ALL_SCOPE_KEY, SPACE_ROLE_LABELS, SPACE_ROLES } from '@/shared/constants/enums'
import { useAuth } from '@/hooks/useAuth'
import { useCreateSpace, useDeleteSpace, useRenameSpace, useSpaces } from '../queries'
import SpaceNameDialog from '../components/SpaceNameDialog'

// 공간 목록. 들어가 있는 공간이 보이고, 최고관리자에게는 들어가지 않은 공간도 이름과 인원까지 보인다.
export default function SpaceListPage() {
  const navigate = useNavigate()
  const toast = useToast()
  const { isSuperAdmin } = useAuth()
  const { data: spaces = [], isLoading } = useSpaces()
  const [creating, setCreating] = useState(false)
  const [renaming, setRenaming] = useState(null)
  const [deleting, setDeleting] = useState(null)
  const createMutation = useCreateSpace()
  const renameMutation = useRenameSpace()
  const deleteMutation = useDeleteSpace()
  const onError = (error) => toast.error(error?.message ?? '처리하지 못했습니다. 다시 시도해주세요.')

  if (isLoading) {
    return (
      <div className="flex justify-center py-24">
        <Spinner />
      </div>
    )
  }

  return (
    <section className="space-y-4">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <p className="text-sm leading-6 text-slate-500">
          공간에 들어가 있으면 그 공간의 자료와 위키를 보고, 자료를 올릴 수 있습니다.
          <br />
          승인과 수정은 공간 관리자가 합니다.
        </p>
        {isSuperAdmin && (
          <Button onClick={() => setCreating(true)}>
            <Plus className="size-4" /> 공간 만들기
          </Button>
        )}
      </div>

      <Card className="divide-y divide-slate-100">
        {spaces.map((space) => (
          <SpaceRow
            key={space.scopeKey}
            space={space}
            canChange={isSuperAdmin && space.scopeKey !== ALL_SCOPE_KEY}
            onOpen={() => navigate(`/spaces/${space.scopeKey}`)}
            onRename={() => setRenaming(space)}
            onDelete={() => setDeleting(space)}
          />
        ))}
      </Card>

      {creating && (
        <SpaceNameDialog
          title="공간 만들기"
          confirmLabel="만들기"
          pending={createMutation.isPending}
          onClose={() => setCreating(false)}
          onConfirm={(name) =>
            createMutation.mutate(
              { name },
              {
                onSuccess: () => {
                  setCreating(false)
                  toast.success('공간을 만들었습니다. 지금은 내가 관리자입니다.')
                },
                onError,
              },
            )
          }
        />
      )}
      {renaming && (
        <SpaceNameDialog
          title="공간 이름 바꾸기"
          initialName={renaming.name}
          confirmLabel="바꾸기"
          pending={renameMutation.isPending}
          onClose={() => setRenaming(null)}
          onConfirm={(name) =>
            renameMutation.mutate(
              { scopeKey: renaming.scopeKey, name },
              {
                onSuccess: () => {
                  setRenaming(null)
                  toast.success('공간 이름을 바꿨습니다.')
                },
                onError,
              },
            )
          }
        />
      )}
      {deleting && (
        <DeleteSpaceDialog
          space={deleting}
          pending={deleteMutation.isPending}
          onClose={() => setDeleting(null)}
          onConfirm={() =>
            deleteMutation.mutate(deleting.scopeKey, {
              onSuccess: () => {
                setDeleting(null)
                toast.success('공간을 지웠습니다.')
              },
              onError,
            })
          }
        />
      )}
    </section>
  )
}

function SpaceRow({ space, canChange, onOpen, onRename, onDelete }) {
  const isAll = space.scopeKey === ALL_SCOPE_KEY
  return (
    <div className="flex flex-wrap items-center justify-between gap-3 px-5 py-4">
      <div className="min-w-0">
        <p className="flex flex-wrap items-center gap-2 font-semibold text-slate-900">
          {isAll ? (
            space.name
          ) : (
            <Link to={`/spaces/${space.scopeKey}`} className="focus-ring rounded hover:text-primary-600">
              {space.name}
            </Link>
          )}
          {space.myRole && (
            <Badge tone={space.myRole === SPACE_ROLES.MANAGER ? 'primary' : 'neutral'}>
              {SPACE_ROLE_LABELS[space.myRole]}
            </Badge>
          )}
          {!isAll && !space.myRole && <Badge tone="neutral">들어가 있지 않음</Badge>}
          {!isAll && space.managerCount === 0 && <Badge tone="warning">관리자 없음</Badge>}
        </p>
        <p className="mt-1 text-xs text-slate-500">
          {isAll
            ? '모든 사람이 봅니다. 최고관리자가 승인하고 고칩니다.'
            : `${space.memberCount}명 · 관리자 ${space.managerCount}명`}
        </p>
      </div>
      <div className="flex gap-2">
        {canChange && (
          <>
            <Button size="sm" variant="ghost" onClick={onRename}>
              이름 바꾸기
            </Button>
            <Button size="sm" variant="ghost" className="text-rose-600" onClick={onDelete}>
              지우기
            </Button>
          </>
        )}
        {!isAll && (
          <Button size="sm" variant="outline" onClick={onOpen}>
            구성원
          </Button>
        )}
      </div>
    </div>
  )
}

// 자료와 위키까지 함께 사라지고 되돌릴 수 없다. 이름을 그대로 적어야 지울 수 있다.
function DeleteSpaceDialog({ space, pending, onClose, onConfirm }) {
  const [typed, setTyped] = useState('')
  return (
    <Modal
      open
      onClose={pending ? undefined : onClose}
      title={`「${space.name}」 공간을 지울까요?`}
      footer={
        <>
          <Button variant="outline" onClick={onClose} disabled={pending}>
            취소
          </Button>
          <Button variant="danger" loading={pending} disabled={typed !== space.name} onClick={onConfirm}>
            지우기
          </Button>
        </>
      }
    >
      <div className="space-y-4">
        <p className="text-sm leading-6 text-slate-600">
          이 공간의 원본 자료와 지난 버전, 위키가 모두 지워지고 되돌릴 수 없습니다. 이 공간에만 공개한 일정도 함께
          지워집니다.
        </p>
        <Input
          label={`계속하려면 공간 이름 「${space.name}」을 적어 주세요`}
          value={typed}
          onChange={(event) => setTyped(event.target.value)}
        />
      </div>
    </Modal>
  )
}
