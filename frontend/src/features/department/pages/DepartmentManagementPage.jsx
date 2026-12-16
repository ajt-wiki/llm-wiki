import { useMemo, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Info, Plus } from 'lucide-react'
import Button from '@/components/ui/Button'
import Card from '@/components/ui/Card'
import ConfirmDialog from '@/components/ui/ConfirmDialog'
import EmptyState from '@/components/ui/EmptyState'
import Input from '@/components/ui/Input'
import Modal from '@/components/ui/Modal'
import Spinner from '@/components/ui/Spinner'
import { useToast } from '@/components/ui'
import { qk } from '@/shared/api/queryKeys'
import { cn } from '@/shared/lib/cn'
import { sanitizePlainName } from '@/shared/lib/sanitizePlainName'
import {
  createDepartment,
  deleteDepartment,
  fetchDepartmentMembers,
  fetchDepartments,
  updateDepartment,
} from '../api'
import { isDefaultDepartment } from '../defaultDepartment'

const AVATAR_TONES = [
  'bg-blue-100 text-blue-700',
  'bg-rose-100 text-rose-700',
  'bg-emerald-100 text-emerald-700',
  'bg-amber-100 text-amber-700',
  'bg-violet-100 text-violet-700',
  'bg-cyan-100 text-cyan-700',
]

const DEPARTMENT_NAME_MAX_LENGTH = 20

function DepartmentAvatar({ department, index }) {
  return (
    <span className={cn('flex size-8 items-center justify-center rounded-xl text-sm font-bold', AVATAR_TONES[index % AVATAR_TONES.length])}>
      {department.name.slice(0, 1)}
    </span>
  )
}

export default function DepartmentManagementPage() {
  const queryClient = useQueryClient()
  const toast = useToast()
  const [newName, setNewName] = useState('')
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

  const totalMembers = departments.reduce(
    (total, department) => total + (memberCounts[department.departmentId] ?? 0),
    0,
  )

  const refresh = async () => {
    await Promise.all([
      queryClient.invalidateQueries({ queryKey: qk.departments.all }),
      queryClient.invalidateQueries({ queryKey: qk.users.all }),
    ])
  }

  const createMutation = useMutation({
    mutationFn: () => createDepartment({ name: newName.trim() }),
    onSuccess: async () => {
      setNewName('')
      await refresh()
      toast.success('부서가 추가되었습니다.')
    },
    onError: (error) => toast.error(error.message ?? '부서를 추가하지 못했습니다.'),
  })

  const editMutation = useMutation({
    mutationFn: () => updateDepartment(editing.departmentId, { name: editName.trim() }),
    onSuccess: async () => {
      await refresh()
      setEditing(null)
      toast.success('부서 이름이 바뀌었습니다.')
    },
    onError: (error) => toast.error(error.message ?? '부서 이름을 바꾸지 못했습니다.'),
  })

  const deleteMutation = useMutation({
    mutationFn: () => deleteDepartment(deleteTarget.departmentId),
    onSuccess: async () => {
      setDeleteTarget(null)
      await refresh()
      toast.success('부서가 삭제되었습니다.')
    },
    onError: (error) => {
      setDeleteTarget(null)
      toast.error(error.message ?? '부서를 삭제하지 못했습니다.')
    },
  })

  const openEditModal = (department) => {
    setEditing(department)
    setEditName(department.name)
  }

  if (departmentsQuery.isLoading || membersQuery.isLoading) {
    return <div className="flex justify-center py-24"><Spinner /></div>
  }

  return (
    <div className="space-y-5">
      <Card className="overflow-hidden">
        <div className="flex flex-wrap items-start justify-between gap-4 px-5 py-4">
          <div>
            <div className="flex items-center gap-2">
              <h2 className="text-lg font-bold text-slate-900">부서 현황</h2>
              <span className="rounded-full bg-primary-50 px-2.5 py-1 text-xs font-semibold text-primary-600">
                {departments.length}개
              </span>
            </div>
            <p className="mt-1 text-sm text-slate-400">
              직원의 소속을 나타냅니다. 무엇을 볼 수 있는지는 부서가 아니라 공간으로 정합니다.
            </p>
          </div>
          <div className="rounded-xl bg-slate-100 px-4 py-2 text-sm text-slate-500">
            소속 인원 <strong className="ml-2 text-slate-900">{totalMembers}명</strong>
          </div>
        </div>

        <form
          className="mx-5 mb-4 flex flex-wrap items-center gap-3 rounded-xl border border-primary-200 bg-primary-50/40 p-3"
          onSubmit={(event) => {
            event.preventDefault()
            if (!newName.trim()) {
              toast.error('추가할 부서명을 입력해주세요.')
              return
            }
            createMutation.mutate()
          }}
        >
          <div className="flex shrink-0 items-center gap-2 font-semibold text-slate-800">
            <span className="flex size-8 items-center justify-center rounded-lg bg-primary-600 text-white">
              <Plus className="size-4" />
            </span>
            부서 추가
          </div>
          <div className="min-w-56 flex-1">
            <input
              value={newName}
              maxLength={DEPARTMENT_NAME_MAX_LENGTH}
              onChange={(event) => setNewName(sanitizePlainName(event.target.value))}
              placeholder="추가할 부서명 입력"
              aria-invalid={newName.length >= DEPARTMENT_NAME_MAX_LENGTH}
              className="focus-ring h-10 w-full rounded-lg border border-slate-200 bg-white px-3 text-sm"
            />
            {newName.length >= DEPARTMENT_NAME_MAX_LENGTH && (
              <p className="mt-1 text-xs text-rose-600">
                * 부서명은 최대 {DEPARTMENT_NAME_MAX_LENGTH}자까지 입력할 수 있습니다.
              </p>
            )}
          </div>
          <Button type="submit" loading={createMutation.isPending}>부서 추가</Button>
        </form>

        {departments.length === 0 ? (
          <EmptyState title="등록된 부서가 없습니다." />
        ) : (
          <div className="overflow-x-auto border-t border-slate-200">
            <table className="w-full min-w-[560px] border-collapse text-sm">
              <thead className="border-y border-slate-100 bg-slate-50 text-xs text-slate-500">
                <tr>
                  <th className="px-5 py-3 text-center">부서명</th>
                  <th className="px-5 py-3 text-center">인원 수</th>
                  <th className="px-5 py-3 text-center">관리</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100">
                {departments.map((department, index) => {
                  const count = memberCounts[department.departmentId] ?? 0
                  return (
                    <tr key={department.departmentId}>
                      <td className="px-5 py-3">
                        <div className="flex items-center gap-3">
                          <DepartmentAvatar department={department} index={index} />
                          <span className="font-semibold text-slate-800">{department.name}</span>
                        </div>
                      </td>
                      <td className="px-5 py-3 text-center font-semibold text-slate-700">{count}명</td>
                      <td className="px-5 py-3 text-center">
                        <div className="flex flex-nowrap items-center justify-center gap-2">
                          {/* 기본 부서는 이름을 바꿀 수 없다 — 눌러도 실패하는 버튼을 두지 않는다. */}
                          {!isDefaultDepartment(department) && (
                            <Button
                              size="sm"
                              variant="outline"
                              onClick={() => openEditModal(department)}
                            >
                              이름 바꾸기
                            </Button>
                          )}

                          {isDefaultDepartment(department) ? (
                            // 시스템 기본 부서('미지정')는 삭제할 수 없어 삭제 버튼을 렌더링하지 않는다(S15P11B106-146).
                            <span className="text-xs font-medium text-slate-400">기본 부서</span>
                          ) : (
                            <span className="group relative inline-flex">
                              <Button
                                size="sm"
                                variant="outline"
                                className="border-rose-200 text-rose-600 hover:bg-rose-50"
                                disabled={count > 0}
                                onClick={() => setDeleteTarget(department)}
                              >
                                삭제
                              </Button>
                              {count > 0 && (
                                <span
                                  role="tooltip"
                                  className="pointer-events-none absolute bottom-[calc(100%+8px)] right-0 z-20 hidden whitespace-nowrap rounded-lg bg-slate-900 px-3 py-2 text-xs font-medium text-white shadow-lg group-hover:block"
                                >
                                  소속 인원 {count}명이 있어 삭제할 수 없습니다.
                                  <span className="absolute -bottom-1 right-5 size-2 rotate-45 bg-slate-900" />
                                </span>
                              )}
                            </span>
                          )}
                        </div>
                      </td>
                    </tr>
                  )
                })}
              </tbody>
            </table>
          </div>
        )}

        <div className="flex items-center gap-2 border-t border-slate-100 bg-primary-50/40 px-5 py-3 text-xs text-slate-500">
          <Info className="size-4 text-primary-500" />
          소속된 사람이 한 명이라도 남아 있으면 부서를 지울 수 없습니다.
        </div>
      </Card>

      <Modal
        open={Boolean(editing)}
        onClose={editMutation.isPending ? undefined : () => setEditing(null)}
        closeOnOverlay={!editMutation.isPending}
        showClose={false}
        size="lg"
        footerClassName="bg-slate-50 px-6 py-4"
        footer={
          <>
            <Button variant="outline" onClick={() => setEditing(null)} disabled={editMutation.isPending}>
              취소
            </Button>
            <Button
              onClick={() => editMutation.mutate()}
              loading={editMutation.isPending}
              disabled={!editName.trim()}
            >
              저장
            </Button>
          </>
        }
      >
        <h2 className="text-xl font-bold text-slate-900">부서 이름 바꾸기</h2>

        <div className="mt-5">
          <Input
            label="부서명"
            required
            value={editName}
            maxLength={DEPARTMENT_NAME_MAX_LENGTH}
            onChange={(event) => setEditName(sanitizePlainName(event.target.value))}
            placeholder="부서명"
            error={
              editName.length >= DEPARTMENT_NAME_MAX_LENGTH
                ? `* 부서명은 최대 ${DEPARTMENT_NAME_MAX_LENGTH}자까지 입력할 수 있습니다.`
                : undefined
            }
          />
        </div>
      </Modal>

      <ConfirmDialog
        open={Boolean(deleteTarget)}
        onClose={() => setDeleteTarget(null)}
        onConfirm={() => deleteMutation.mutate()}
        title="부서를 삭제할까요?"
        description={`${deleteTarget?.name ?? ''} 부서는 삭제 후 복구할 수 없습니다.`}
        confirmLabel="삭제"
        tone="danger"
        loading={deleteMutation.isPending}
      />
    </div>
  )
}
