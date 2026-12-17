import { useMemo, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Button, ConfirmDialog, DataTable, EmptyState, Input, Modal, useToast } from '@/components/ui'
import AddNameForm from '@/components/ui/AddNameForm'
import { qk } from '@/shared/api/queryKeys'
import { sanitizePlainName } from '@/shared/lib/sanitizePlainName'
import {
  createDepartment,
  deleteDepartment,
  fetchDepartmentMembers,
  fetchDepartments,
  updateDepartment,
} from '../api'
import { isDefaultDepartment } from '../defaultDepartment'

const DEPARTMENT_NAME_MAX_LENGTH = 20

export default function DepartmentManagementPage() {
  const queryClient = useQueryClient()
  const toast = useToast()
  const [editing, setEditing] = useState(null)
  const [editName, setEditName] = useState('')
  const [deleteTarget, setDeleteTarget] = useState(null)

  const departmentsQuery = useQuery({
    queryKey: qk.departments.list,
    queryFn: fetchDepartments,
  })
  const membersQuery = useQuery({
    queryKey: qk.users.list({ departmentManagement: true }),
    queryFn: fetchDepartmentMembers,
  })

  // 기본 부서('미지정')를 맨 위에 둔다 (S15P11B106-250). 부서 없는 사람이 모이는 자리라
  // 가장 먼저 확인해야 하고, 다른 부서와 성격이 달라 섞여 있으면 눈에 띄지 않는다.
  // 나머지 순서는 서버가 준 그대로 유지한다.
  const departments = useMemo(() => {
    const visible = departmentsQuery.data ?? []
    return [
      ...visible.filter(isDefaultDepartment),
      ...visible.filter((department) => !isDefaultDepartment(department)),
    ]
  }, [departmentsQuery.data])
  const memberCounts = useMemo(() => {
    const counts = {}
    ;(membersQuery.data ?? []).forEach((member) => {
      const id = member.department?.departmentId
      if (id) counts[id] = (counts[id] ?? 0) + 1
    })
    return counts
  }, [membersQuery.data])

  const refresh = async () => {
    await Promise.all([
      queryClient.invalidateQueries({ queryKey: qk.departments.all }),
      queryClient.invalidateQueries({ queryKey: qk.users.all }),
    ])
  }

  const createMutation = useMutation({
    mutationFn: (name) => createDepartment({ name }),
    onSuccess: async () => {
      await refresh()
      toast.success('부서를 추가했습니다.')
    },
    onError: (error) => toast.error(error.message ?? '부서를 추가하지 못했습니다.'),
  })

  const editMutation = useMutation({
    mutationFn: () => updateDepartment(editing.departmentId, { name: editName.trim() }),
    onSuccess: async () => {
      await refresh()
      setEditing(null)
      toast.success('부서 이름을 바꿨습니다.')
    },
    onError: (error) => toast.error(error.message ?? '부서 이름을 바꾸지 못했습니다.'),
  })

  const deleteMutation = useMutation({
    mutationFn: () => deleteDepartment(deleteTarget.departmentId),
    onSuccess: async () => {
      setDeleteTarget(null)
      await refresh()
      toast.success('부서를 지웠습니다.')
    },
    onError: (error) => {
      setDeleteTarget(null)
      toast.error(error.message ?? '부서를 지우지 못했습니다.')
    },
  })

  const openEditModal = (department) => {
    setEditing(department)
    setEditName(department.name)
  }

  const columns = [
    {
      key: 'name',
      header: '부서',
      className: 'cell-name truncate',
      render: (department) => <span className="font-semibold text-slate-900">{department.name}</span>,
    },
    {
      key: 'members',
      header: '사람',
      className: 'tabular-nums',
      render: (department) => `${memberCounts[department.departmentId] ?? 0}명`,
    },
    {
      key: 'actions',
      header: '',
      className: 'py-1.5',
      render: (department) => {
        // 기본 부서('미지정')는 부서가 없는 사람이 모이는 자리라 이름을 바꾸거나 지울 수 없다(S15P11B106-146).
        if (isDefaultDepartment(department)) {
          return <span className="ml-auto px-3 py-1.5 text-xs text-slate-500">기본 부서</span>
        }
        const count = memberCounts[department.departmentId] ?? 0
        return (
          <div className="ml-auto flex gap-1">
            <Button size="sm" variant="ghost" onClick={() => openEditModal(department)}>
              이름 바꾸기
            </Button>
            <Button
              size="sm"
              variant="ghost"
              disabled={count > 0}
              title={count > 0 ? `${count}명이 남아 있어 지울 수 없습니다.` : undefined}
              onClick={() => setDeleteTarget(department)}
            >
              지우기
            </Button>
          </div>
        )
      },
    },
  ]

  return (
    <section>
      <p className="mb-3 text-sm leading-6 break-keep text-slate-600">
        직원의 소속을 나타냅니다. 무엇을 볼 수 있는지는 부서가 아니라 공간으로 정합니다. 사람이 남아 있는 부서는
        지울 수 없습니다.
      </p>
      <div className="mb-3 flex">
        <AddNameForm
          label="새 부서 이름"
          maxLength={DEPARTMENT_NAME_MAX_LENGTH}
          pending={createMutation.isPending}
          onAdd={(name, reset) => createMutation.mutate(name, { onSuccess: reset })}
        />
      </div>
      <DataTable
        columns={columns}
        rows={departments}
        rowKey="departmentId"
        loading={departmentsQuery.isLoading || membersQuery.isLoading}
        tableClassName="min-w-[420px]"
        emptyState={<EmptyState title="부서가 없습니다" />}
      />

      <Modal
        open={Boolean(editing)}
        title="부서 이름 바꾸기"
        onClose={editMutation.isPending ? undefined : () => setEditing(null)}
        closeOnOverlay={!editMutation.isPending}
        onSubmit={() => editName.trim() && !editMutation.isPending && editMutation.mutate()}
        footer={
          <>
            <Button variant="outline" onClick={() => setEditing(null)} disabled={editMutation.isPending}>
              취소
            </Button>
            <Button
              type="submit"
              loading={editMutation.isPending}
              disabled={!editName.trim()}
            >
              저장
            </Button>
          </>
        }
      >
        <Input
          label="부서 이름"
          required
          value={editName}
          maxLength={DEPARTMENT_NAME_MAX_LENGTH}
          onChange={(event) => setEditName(sanitizePlainName(event.target.value))}
          error={
            editName.length >= DEPARTMENT_NAME_MAX_LENGTH
              ? `이름은 최대 ${DEPARTMENT_NAME_MAX_LENGTH}자까지 적을 수 있습니다.`
              : undefined
          }
        />
      </Modal>

      <ConfirmDialog
        open={Boolean(deleteTarget)}
        onClose={() => setDeleteTarget(null)}
        onConfirm={() => deleteMutation.mutate()}
        title="부서를 지울까요?"
        description={`「${deleteTarget?.name ?? ''}」 부서를 지우면 되돌릴 수 없습니다.`}
        confirmLabel="지우기"
        tone="danger"
        loading={deleteMutation.isPending}
      />
    </section>
  )
}
