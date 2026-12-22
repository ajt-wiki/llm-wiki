import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { ConfirmDialog, Select, useToast } from '@/components/ui'
import LoadError from '@/components/ui/LoadError'
import { qk } from '@/shared/api/queryKeys'
import { changeInquiryAssignee, fetchInquiries, fetchInquiryAssignees } from '../api'
import { handOverOptions, handOverPending } from '../handOver'

/**
 * 답하지 않은 문의를 맡은 사람이라 비활성화·관리자 해제·공간 삭제가 막혔을 때 연다.
 * 그 사람들의 문의를 고른 담당자에게 모두 넘긴 뒤 onDone 으로 하려던 일을 이어서 한다.
 * people = [{ userId, name, pendingCount? }] — 서버가 막힌 까닭으로 알려 준 사람들(blockedAssignees).
 * keepOutIds = 하려던 일 때문에 문의를 맡지 못하게 될 수 있어 넘겨받을 사람에서 뺄 사람.
 */
export default function HandOverInquiriesDialog({ people, keepOutIds = [], onClose, onDone }) {
  const queryClient = useQueryClient()
  const toast = useToast()
  const [toId, setToId] = useState('')
  const [tried, setTried] = useState(false)
  const assigneesQuery = useQuery({ queryKey: qk.inquiries.assignees, queryFn: () => fetchInquiryAssignees() })
  const fromIds = people.map((person) => String(person.userId))
  const options = handOverOptions(assigneesQuery.data?.items ?? [], fromIds, keepOutIds.map(String))
  const pendingCount = people.reduce((sum, person) => sum + (person.pendingCount ?? 0), 0)

  const mutation = useMutation({
    mutationFn: () => handOverPending({ fromIds, toId, fetchPage: fetchInquiries, change: changeInquiryAssignee }),
    onSuccess: async (moved) => {
      await queryClient.invalidateQueries({ queryKey: qk.inquiries.all })
      if (moved > 0) toast.success(`문의 ${moved}건을 넘겼습니다.`)
      onDone()
    },
    onError: (error) => toast.error(error.message ?? '문의를 넘기지 못했습니다.'),
  })

  const confirm = () => {
    setTried(true)
    if (toId) mutation.mutate()
  }

  return (
    <ConfirmDialog
      open
      onClose={onClose}
      onConfirm={confirm}
      title="맡은 문의를 넘길까요?"
      description={`${people.map((person) => person.name).join(', ')} 님이 아직 답하지 않은 문의${pendingCount > 0 ? ` ${pendingCount}건을` : '를'} 넘긴 뒤 하던 일을 이어서 합니다.`}
      confirmLabel="넘기고 계속"
      loading={mutation.isPending}
    >
      <Select
        label="넘겨받을 사람"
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
            '넘겨받을 사람을 골라 주세요.'
          ) : undefined
        }
        onChange={(event) => setToId(event.target.value)}
      />
    </ConfirmDialog>
  )
}
