import { useEffect, useState } from 'react'
import { useForm } from 'react-hook-form'
import { zodResolver } from '@hookform/resolvers/zod'
import { differenceInCalendarDays, format } from 'date-fns'
import { Modal, Button, Input, Textarea, ConfirmDialog } from '@/components/ui'
import { useToast } from '@/components/ui'
import { adminScheduleFormSchema } from '@/shared/validation/scheduleAdmin'
import { applyFieldErrors } from '@/shared/lib/fieldErrors'
import { SCHEDULE_VISIBILITY } from '@/shared/constants/enums'
import {
  useApproveSchedule,
  useDeleteSchedule,
  useUpdateSchedule,
} from '@/features/schedule/useSchedules'
import ScheduleScopeField from './ScheduleScopeField'

function toLocalInput(date) {
  return format(new Date(date), "yyyy-MM-dd'T'HH:mm")
}

function draftValues(draft) {
  return {
    title: draft?.title ?? '',
    visibilityType: draft?.visibilityType ?? SCHEDULE_VISIBILITY.ALL,
    scopeKeys: draft?.scopeKeys ?? [],
    startAt: draft ? toLocalInput(draft.start) : '',
    endAt: draft ? toLocalInput(draft.end) : '',
    location: draft?.location ?? '',
    content: draft?.content ?? '',
  }
}

// 5-1R 일정 상세(초안 검수). 관리자가 AI 추출 초안을 수정·승인하거나 거부한다.
// 수정 내용이 있으면 승인 전에 PATCH로 먼저 반영한다.
// 거부는 하드 삭제(FR-SCH-003)라 확인 모달을 거친다.
export default function ScheduleDraftDetailModal({ open, onClose, draft }) {
  const toast = useToast()
  const approveMutation = useApproveSchedule()
  const updateMutation = useUpdateSchedule()
  const deleteMutation = useDeleteSchedule()
  const [confirmReject, setConfirmReject] = useState(false)

  const {
    register,
    handleSubmit,
    reset,
    watch,
    setValue,
    setError,
    formState: { errors, isSubmitting, isDirty },
  } = useForm({ resolver: zodResolver(adminScheduleFormSchema) })

  useEffect(() => {
    if (open && draft) reset(draftValues(draft))
  }, [open, draft, reset])

  const startAtValue = watch('startAt')
  const endAtValue = watch('endAt')

  if (!draft) return null

  const setScope = (scope) => {
    setValue('visibilityType', scope.visibilityType, { shouldDirty: true })
    setValue('scopeKeys', scope.scopeKeys, { shouldValidate: true, shouldDirty: true })
  }

  // 다일(멀티데이) 여부. 종료일이 시작일과 다르면 며칠에 걸치는지 안내한다.
  const startDate = startAtValue ? new Date(startAtValue) : null
  const endDate = endAtValue ? new Date(endAtValue) : null
  const spanDays =
    startDate && endDate && !Number.isNaN(startDate.getTime()) && !Number.isNaN(endDate.getTime())
      ? differenceInCalendarDays(endDate, startDate) + 1
      : 1

  // 출처 문서는 관리자 상세 응답(sourceDocument)에만 실린다.
  const sourceDocument = draft.raw?.sourceDocument ?? null

  const onApprove = async (values) => {
    const payload = {
      title: values.title,
      content: values.content || null,
      targetText: draft.targetText ?? null,
      location: values.location || null,
      visibilityType: values.visibilityType,
      scopeKeys: values.visibilityType === SCHEDULE_VISIBILITY.ALL ? [] : values.scopeKeys,
      startAt: new Date(values.startAt).toISOString(),
      endAt: new Date(values.endAt).toISOString(),
    }
    try {
      // 검수 중 수정한 내용이 있으면 승인 전에 먼저 저장한다.
      // S15P11B106-87: 마지막으로 본 초안의 updatedAt을 expectedUpdatedAt으로 보내 동시 수정 충돌을 막는다.
      if (isDirty) {
        await updateMutation.mutateAsync({ scheduleId: draft.id, expectedUpdatedAt: draft.updatedAt, ...payload })
      }
      await approveMutation.mutateAsync(draft.id)
      toast.success('일정을 승인했습니다', '이제 고른 사람들의 달력에 보입니다.')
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

  const handleReject = async () => {
    try {
      await deleteMutation.mutateAsync(draft.id)
      toast.success('거부했습니다')
      setConfirmReject(false)
      onClose?.()
    } catch (err) {
      toast.error('거부하지 못했습니다', err.message)
      setConfirmReject(false)
    }
  }

  return (
    <Modal
      open={open}
      onClose={onClose}
      title="AI가 찾은 일정"
      description="틀린 곳이 있으면 고친 뒤 승인하세요. 승인하면 고른 사람들의 달력에 바로 보입니다."
      size="lg"
      footerClassName="justify-between"
      footer={
        <>
          <Button variant="ghost" className="-ml-3" onClick={() => setConfirmReject(true)}>
            거부
          </Button>
          <div className="flex gap-2">
            <Button variant="outline" onClick={onClose}>
              닫기
            </Button>
            <Button
              type="submit"
              form="schedule-draft-detail-form"
              loading={isSubmitting || updateMutation.isPending || approveMutation.isPending}
            >
              승인
            </Button>
          </div>
        </>
      }
    >
      <form
        id="schedule-draft-detail-form"
        onSubmit={handleSubmit(onApprove)}
        className="space-y-4"
        noValidate
      >
        <Input label="제목" required error={errors.title?.message} {...register('title')} />

        <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
          <Input
            label="시작 일시"
            required
            type="datetime-local"
            error={errors.startAt?.message}
            {...register('startAt')}
          />
          <Input
            label="종료 일시"
            required
            type="datetime-local"
            error={errors.endAt?.message}
            {...register('endAt')}
          />
        </div>

        {spanDays > 1 && (
          <p className="text-sm text-slate-600">{spanDays}일 동안 이어지는 일정입니다.</p>
        )}

        {/* TODO(API): 일정 응답에 작성자 필드가 없어 와이어프레임의 "작성자" 항목은 생략한다.
            추가되면 장소 옆 2열로 함께 표시한다. */}
        <Input label="장소" placeholder="장소(선택)" error={errors.location?.message} {...register('location')} />

        <Textarea label="상세 내용" placeholder="상세 내용(선택)" rows={4} {...register('content')} />

        {/* 파일 이름은 상세 응답(GET /api/v1/schedules/:scheduleId)에만 있다. 목록에서 모르면 적지 않는다. */}
        {sourceDocument?.originalFileName && (
          <p className="text-sm text-slate-600">
            찾은 파일: <span className="font-medium text-slate-900">{sourceDocument.originalFileName}</span>
          </p>
        )}

        <ScheduleScopeField
            visibilityType={watch('visibilityType')}
            scopeKeys={watch('scopeKeys') ?? []}
            currentKeys={draft.scopeKeys}
            error={errors.scopeKeys?.message}
            onChange={setScope}
          />

        {errors.root && (
          <p className="text-sm font-semibold text-rose-700">{errors.root.message}</p>
        )}
      </form>

      <ConfirmDialog
        open={confirmReject}
        onClose={() => setConfirmReject(false)}
        onConfirm={handleReject}
        title="이 일정을 거부할까요?"
        description="바로 지워지고 되돌릴 수 없습니다."
        confirmLabel="거부"
        tone="danger"
        loading={deleteMutation.isPending}
      />
    </Modal>
  )
}
