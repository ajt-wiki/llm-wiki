import { useEffect, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useNavigate, useParams } from 'react-router-dom'
import { Button, ConfirmDialog, EmptyState, Spinner, Textarea, useToast } from '@/components/ui'
import LeaveGuard from '@/components/ui/LeaveGuard'
import LoadError from '@/components/ui/LoadError'
import FactList from '@/components/ui/FactList'
import SectionBar, { BackLink } from '@/components/layout/SectionBar'
import { INQUIRY_STATUS } from '@/shared/constants/enums'
import { qk } from '@/shared/api/queryKeys'
import { dayTimeLabel } from '@/shared/lib/dateLabel'
import { listAddress } from '@/shared/lib/listAddress'
import { useAuth } from '@/hooks/useAuth'
import { fetchInquiry, saveInquiryAnswer } from '../api'
import ChangeAssigneeDialog from '../components/ChangeAssigneeDialog'
import { inquiryActionsFor } from '../inquiryActions'
import InquiryAttachments from '../components/InquiryAttachments'
import { InquiryStatus } from '../components/InquiryLabels'
import { personLabel } from '../personLabel'

const ANSWER_MAX_LENGTH = 2000

// 담당자가 문의를 읽고 답한다.
export default function InquiryDetailPage() {
  const { inquiryId } = useParams()
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const toast = useToast()
  const [answer, setAnswer] = useState('')
  const [confirmOpen, setConfirmOpen] = useState(false)
  const [changing, setChanging] = useState(false)
  const { user, isSuperAdmin } = useAuth()
  const { data: inquiry, isLoading, isError, error, refetch } = useQuery({
    queryKey: qk.inquiries.detail(inquiryId),
    queryFn: () => fetchInquiry(inquiryId),
  })

  useEffect(() => {
    if (inquiry?.answer?.content) setAnswer(inquiry.answer.content)
  }, [inquiry])

  const pending = inquiry?.status === INQUIRY_STATUS.PENDING
  const mutation = useMutation({
    mutationFn: () => saveInquiryAnswer(inquiryId, answer.trim()),
    onSuccess: async () => {
      setConfirmOpen(false)
      await queryClient.invalidateQueries({ queryKey: qk.inquiries.all })
      toast.success(pending ? '답변을 보냈습니다.' : '답변을 고쳤습니다.')
      navigate(listAddress('/admin/inquiries'), { state: { saved: true } })
    },
    onError: (error) => {
      setConfirmOpen(false)
      toast.error(error.message ?? '답변을 보내지 못했습니다.')
    },
  })

  if (isLoading) {
    return (
      <div className="flex justify-center py-24">
        <Spinner />
      </div>
    )
  }

  return (
    <section>
      <SectionBar>
        <BackLink to="/admin/inquiries">담당 문의</BackLink>
        {inquiry && inquiryActionsFor(inquiry, { userId: user?.userId, isSuperAdmin }).canChangeAssignee && (
          <div className="-mr-3 ml-auto flex">
            <Button size="sm" variant="ghost" onClick={() => setChanging(true)}>
              다른 담당자에게 넘기기
            </Button>
          </div>
        )}
      </SectionBar>
      {inquiry ? (
        <div className="grid items-start gap-x-10 gap-y-8 lg:grid-cols-[minmax(0,1fr)_17rem]">
          <div className="min-w-0 max-w-3xl">
            <h2 className="text-xl font-bold tracking-tight text-slate-900">{inquiry.title}</h2>
            <p className="mt-4 text-[0.9375rem] leading-7 break-words whitespace-pre-line text-slate-900">
              {inquiry.content}
            </p>
            <InquiryAttachments attachments={inquiry.attachments} />

            <form
              className="mt-8 border-t border-slate-200 pt-6"
              onSubmit={(event) => {
                event.preventDefault()
                if (answer.trim()) setConfirmOpen(true)
              }}
            >
              <Textarea
                label="답변"
                rows={8}
                maxLength={ANSWER_MAX_LENGTH}
                value={answer}
                onChange={(event) => setAnswer(event.target.value)}
              />
              <div className="mt-3 flex flex-wrap items-center gap-x-4 gap-y-2">
                <Button type="submit" disabled={!answer.trim()}>
                  {pending ? '답변 보내기' : '답변 고치기'}
                </Button>
                <p className="text-sm text-slate-600">
                  {pending && '보내면 「답변 완료」로 바뀝니다. '}
                  <span className="tabular-nums">
                    {answer.length} / {ANSWER_MAX_LENGTH}자
                  </span>
                </p>
              </div>
            </form>
          </div>

          <FactList
            labelClassName="w-20"
            items={[
              ['상태', <InquiryStatus key="status" status={inquiry.status} />],
              ['보낸 사람', personLabel(inquiry.author)],
              ['보낸 때', dayTimeLabel(inquiry.createdAt)],
              ['담당자', personLabel(inquiry.assignee)],
            ]}
          />
        </div>
      ) : isError ? (
        <LoadError
          error={error}
          onRetry={refetch}
          title="문의를 불러오지 못했습니다."
          missingTitle="없거나 볼 수 없는 문의입니다."
        />
      ) : (
        <EmptyState title="문의를 찾을 수 없습니다" />
      )}

      {changing && (
        <ChangeAssigneeDialog
          inquiry={inquiry}
          onClose={() => setChanging(false)}
          // 넘기면 더는 이 문의를 볼 수 없다. 최고관리자만 그대로 머문다.
          onChanged={() => isSuperAdmin || navigate(listAddress('/admin/inquiries'))}
        />
      )}
      <LeaveGuard dirty={Boolean(inquiry) && answer.trim() !== (inquiry.answer?.content ?? '').trim()} />
      <ConfirmDialog
        open={confirmOpen}
        onClose={() => setConfirmOpen(false)}
        onConfirm={() => mutation.mutate()}
        title={pending ? '답변을 보낼까요?' : '답변을 고칠까요?'}
        description={`${personLabel(inquiry?.author) ?? '보낸 사람'} 님이 이 답변을 봅니다.`}
        confirmLabel={pending ? '보내기' : '고치기'}
        loading={mutation.isPending}
      />
    </section>
  )
}
