import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { ConfirmDialog, Select, useToast } from '@/components/ui'
import LoadError from '@/components/ui/LoadError'
import { qk } from '@/shared/api/queryKeys'
import { changeInquiryAssignee, fetchInquiryAssignees } from '../api'
import { handOverOptions } from '../handOver'

// 문의 한 건을 다른 담당자에게 넘긴다. 잘못 고른 담당자를 바로잡거나, 맡은 사람이 더 잘 아는 사람에게 넘길 때 쓴다.
export default function ChangeAssigneeDialog({ inquiry, onClose, onChanged }) {
  const queryClient = useQueryClient()
  const toast = useToast()
  const [toId, setToId] = useState('')
  const [tried, setTried] = useState(false)
  const assigneesQuery = useQuery({ queryKey: qk.inquiries.assignees, queryFn: () => fetchInquiryAssignees() })
  const options = handOverOptions(assigneesQuery.data?.items ?? [], [String(inquiry.assignee?.assigneeId)])

  const mutation = useMutation({
    mutationFn: () => changeInquiryAssignee(inquiry.inquiryId, toId),
    onSuccess: async (changed) => {
      await queryClient.invalidateQueries({ queryKey: qk.inquiries.all })
      toast.success(`${changed.assignee?.name ?? '고른 담당자'} 님에게 넘겼습니다.`)
      onChanged?.(changed)
      onClose()
    },
    onError: (error) => toast.error(error.message ?? '담당자를 바꾸지 못했습니다.'),
  })

  return (
    <ConfirmDialog
      open
      onClose={onClose}
      onConfirm={() => {
        setTried(true)
        if (toId) mutation.mutate()
      }}
      title="담당자를 바꿀까요?"
      description="새 담당자가 이 문의를 보고 답합니다."
      confirmLabel="넘기기"
      loading={mutation.isPending}
    >
      <Select
        label="새 담당자"
        required
        value={toId}
        placeholder="담당자 선택"
        options={options}
        error={
          !assigneesQuery.data && assigneesQuery.isError ? (
            <LoadError
              compact
              error={assigneesQuery.error}
              onRetry={assigneesQuery.refetch}
              title="담당자 목록을 불러오지 못했습니다."
              className="inline text-xs leading-normal text-inherit"
            />
          ) : tried && !toId ? (
            '새 담당자를 골라 주세요.'
          ) : undefined
        }
        onChange={(event) => setToId(event.target.value)}
      />
    </ConfirmDialog>
  )
}
