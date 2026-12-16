import { useEffect, useState } from 'react'
import { useForm } from 'react-hook-form'
import { zodResolver } from '@hookform/resolvers/zod'
import { format } from 'date-fns'
import { Trash2 } from 'lucide-react'
import { Modal, Button, Input, Textarea, ConfirmDialog } from '@/components/ui'
import { useToast } from '@/components/ui'
import { adminScheduleFormSchema } from '@/shared/validation/scheduleAdmin'
import { applyFieldErrors } from '@/shared/lib/fieldErrors'
import { SCHEDULE_VISIBILITY } from '@/shared/constants/enums'
import { useAuth } from '@/hooks/useAuth'
import { useManagedSpaces } from '@/features/space/queries'
import ScheduleScopeField from './ScheduleScopeField'
import {
  useCreateSchedule,
  useUpdateSchedule,
  useDeleteSchedule,
} from '@/features/schedule/useSchedules'

function toLocalInput(date) {
  return format(date, "yyyy-MM-dd'T'HH:mm")
}

function defaultValues(initial, defaultDate, defaultScope) {
  if (initial) {
    return {
      title: initial.title ?? '',
      visibilityType: initial.visibilityType ?? SCHEDULE_VISIBILITY.ALL,
      scopeKeys: initial.scopeKeys ?? [],
      startAt: toLocalInput(new Date(initial.start)),
      endAt: toLocalInput(new Date(initial.end)),
      location: initial.location ?? '',
      content: initial.content ?? '',
    }
  }
  const base = defaultDate ? new Date(defaultDate) : new Date()
  base.setHours(9, 0, 0, 0)
  const end = new Date(base)
  end.setHours(10, 0, 0, 0)
  return {
    title: '',
    ...defaultScope,
    startAt: toLocalInput(base),
    endAt: toLocalInput(end),
    location: '',
    content: '',
  }
}

// 전체·공간 일정 등록/수정/삭제 모달.
export default function AdminScheduleFormModal({ open, onClose, initial, defaultDate }) {
  const isEdit = Boolean(initial)
  const toast = useToast()
  const createMutation = useCreateSchedule()
  const updateMutation = useUpdateSchedule()
  const deleteMutation = useDeleteSchedule()
  const { isSuperAdmin } = useAuth()
  const { data: managedSpaces } = useManagedSpaces()
  // 관리하는 공간이 하나면 고를 것이 없으므로 미리 골라 둔다.
  const onlySpace = !isSuperAdmin && managedSpaces.length === 1 ? managedSpaces[0].scopeKey : null
  const [confirmDelete, setConfirmDelete] = useState(false)

  const {
    register,
    handleSubmit,
    reset,
    watch,
    setValue,
    setError,
    formState: { errors, isSubmitting },
  } = useForm({ resolver: zodResolver(adminScheduleFormSchema) })

  useEffect(() => {
    if (!open) return
    const defaultScope = isSuperAdmin
      ? { visibilityType: SCHEDULE_VISIBILITY.ALL, scopeKeys: [] }
      : { visibilityType: SCHEDULE_VISIBILITY.SPACE, scopeKeys: onlySpace ? [onlySpace] : [] }
    reset(defaultValues(initial, defaultDate, defaultScope))
  }, [open, initial, defaultDate, isSuperAdmin, onlySpace, reset])

  const setScope = (scope) => {
    setValue('visibilityType', scope.visibilityType)
    setValue('scopeKeys', scope.scopeKeys, { shouldValidate: true })
  }

  const onSubmit = async (values) => {
    const payload = {
      title: values.title,
      content: values.content || null,
      targetText: null,
      location: values.location || null,
      visibilityType: values.visibilityType,
      scopeKeys: values.visibilityType === SCHEDULE_VISIBILITY.ALL ? [] : values.scopeKeys,
      startAt: new Date(values.startAt).toISOString(),
      endAt: new Date(values.endAt).toISOString(),
    }
    try {
      if (isEdit) {
        // S15P11B106-87: 마지막으로 본 일정의 updatedAt을 expectedUpdatedAt으로 보내 동시 수정 충돌을 막는다.
        await updateMutation.mutateAsync({ scheduleId: initial.id, expectedUpdatedAt: initial.updatedAt, ...payload })
        toast.success('일정을 수정했어요')
      } else {
        await createMutation.mutateAsync(payload)
        toast.success('일정이 등록됐어요')
      }
      onClose?.()
    } catch (err) {
      if (err?.status === 409) {
        toast.error('다른 사용자가 먼저 수정한 일정입니다.', '새로고침 후 다시 시도해주세요.')
        onClose?.()
        return
      }
      applyFieldErrors(err, setError, { fallbackField: 'root' })
    }
  }

  const handleDelete = async () => {
    try {
      await deleteMutation.mutateAsync(initial.id)
      toast.success('일정을 삭제했어요')
      setConfirmDelete(false)
      onClose?.()
    } catch (err) {
      toast.error('삭제하지 못했어요', err.message)
      setConfirmDelete(false)
    }
  }

  return (
    <Modal
      open={open}
      onClose={onClose}
      title={isEdit ? '일정 수정' : '일정 등록'}
      size="md"
      footer={
        <div className="flex w-full items-center justify-between">
          {isEdit ? (
            <Button variant="ghost" onClick={() => setConfirmDelete(true)}>
              <Trash2 className="size-4" />
              삭제
            </Button>
          ) : (
            <span />
          )}
          <div className="flex gap-2">
            <Button variant="outline" onClick={onClose}>
              취소
            </Button>
            <Button type="submit" form="admin-schedule-form" loading={isSubmitting}>
              {isEdit ? '수정' : '등록'}
            </Button>
          </div>
        </div>
      }
    >
      <form id="admin-schedule-form" onSubmit={handleSubmit(onSubmit)} className="space-y-4" noValidate>
        {/* 등록 폼에서만 제목을 30자로 하드 캡한다. 공유 스키마(초안 승인)는 200자 유지. */}
        <Input label="제목" required maxLength={30} placeholder="일정 제목" error={errors.title?.message} {...register('title')} />

        <ScheduleScopeField
          visibilityType={watch('visibilityType')}
          scopeKeys={watch('scopeKeys') ?? []}
          currentKeys={initial?.scopeKeys}
          error={errors.scopeKeys?.message}
          onChange={setScope}
        />

        <div className="grid grid-cols-2 gap-3">
          <Input label="시작" required type="datetime-local" error={errors.startAt?.message} {...register('startAt')} />
          <Input label="종료" required type="datetime-local" error={errors.endAt?.message} {...register('endAt')} />
        </div>
        <Input label="장소" placeholder="장소(선택)" error={errors.location?.message} {...register('location')} />
        <Textarea label="상세" placeholder="상세 내용(선택)" rows={3} {...register('content')} />
        {errors.root && (
          <p className="rounded-lg bg-rose-50 px-3 py-2 text-sm text-rose-600">{errors.root.message}</p>
        )}
      </form>

      <ConfirmDialog
        open={confirmDelete}
        onClose={() => setConfirmDelete(false)}
        onConfirm={handleDelete}
        title="일정을 삭제할까요?"
        description="삭제한 일정은 되돌릴 수 없습니다."
        confirmLabel="삭제"
        tone="danger"
        loading={deleteMutation.isPending}
      />
    </Modal>
  )
}
