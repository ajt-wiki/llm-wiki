import { useState } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { Button, ConfirmDialog, useToast } from '@/components/ui'
import { qk } from '@/shared/api/queryKeys'
import { dayLabel } from '@/shared/lib/dateLabel'
import { useAuth } from '@/hooks/useAuth'
import { deleteInquiry } from '../api'
import { inquiryActionsFor } from '../inquiryActions'
import { personLabel } from '../personLabel'
import ChangeAssigneeDialog from './ChangeAssigneeDialog'
import InquiryAttachments from './InquiryAttachments'
import { InquiryStatus } from './InquiryLabels'

// 내가 보낸 문의 한 건. 답을 받기 전에는 담당자를 바꾸거나 문의를 거둘 수 있다.
export default function MyInquiryArticle({ inquiry, onWithdrawn }) {
  const { user, isSuperAdmin } = useAuth()
  const queryClient = useQueryClient()
  const toast = useToast()
  const [changing, setChanging] = useState(false)
  const [withdrawing, setWithdrawing] = useState(false)
  const { answer } = inquiry
  const assignee = personLabel(inquiry.assignee)
  const actions = inquiryActionsFor(inquiry, { userId: user?.userId, isSuperAdmin })

  const withdraw = useMutation({
    mutationFn: () => deleteInquiry(inquiry.inquiryId),
    onSuccess: async () => {
      setWithdrawing(false)
      await queryClient.invalidateQueries({ queryKey: qk.inquiries.all })
      toast.success('문의를 거뒀습니다.')
      onWithdrawn()
    },
    onError: (error) => {
      setWithdrawing(false)
      toast.error(error.message ?? '문의를 거두지 못했습니다.')
    },
  })

  return (
    <article className="max-w-3xl px-6 py-6">
      <h2 className="text-xl font-bold tracking-tight text-slate-900">{inquiry.title}</h2>
      <div className="mt-1.5 flex flex-wrap items-center gap-x-4 gap-y-1 text-sm text-slate-600">
        <InquiryStatus status={inquiry.status} />
        <span>{dayLabel(inquiry.createdAt)}에 보냄</span>
        {assignee && <span>담당 {assignee}</span>}
      </div>
      {(actions.canChangeAssignee || actions.canWithdraw) && (
        <div className="mt-3 -ml-3 flex flex-wrap gap-1">
          {actions.canChangeAssignee && (
            <Button size="sm" variant="ghost" onClick={() => setChanging(true)}>
              담당자 바꾸기
            </Button>
          )}
          {actions.canWithdraw && (
            <Button size="sm" variant="ghost" onClick={() => setWithdrawing(true)}>
              문의 거두기
            </Button>
          )}
        </div>
      )}
      <p className="mt-6 text-[0.9375rem] leading-7 break-words whitespace-pre-line text-slate-900">{inquiry.content}</p>
      <InquiryAttachments attachments={inquiry.attachments} />

      <section className="mt-8 border-t border-slate-200 pt-6">
        {answer?.content ? (
          <>
            <h3 className="text-sm font-bold text-slate-900">
              {answer.adminName ?? inquiry.assignee?.name ?? '담당자'} 님의 답변
              <span className="ml-2.5 font-normal text-slate-600">
                {dayLabel(answer.createdAt)}
                {answer.updatedAt && answer.updatedAt !== answer.createdAt && ', 고침'}
              </span>
            </h3>
            <p className="mt-2.5 text-[0.9375rem] leading-7 break-words whitespace-pre-line text-slate-900">
              {answer.content}
            </p>
          </>
        ) : (
          <p className="text-sm text-slate-600">아직 답변이 없습니다. 담당자가 답하면 여기에 나타납니다.</p>
        )}
      </section>

      {changing && <ChangeAssigneeDialog inquiry={inquiry} onClose={() => setChanging(false)} />}
      <ConfirmDialog
        open={withdrawing}
        onClose={() => setWithdrawing(false)}
        onConfirm={() => withdraw.mutate()}
        title="문의를 거둘까요?"
        description="거두면 담당자도 볼 수 없고 되살릴 수 없습니다."
        confirmLabel="거두기"
        tone="danger"
        loading={withdraw.isPending}
      />
    </article>
  )
}
