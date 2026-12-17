import StateText from '@/components/ui/StateText'
import {
  INQUIRY_PRIORITY,
  INQUIRY_PRIORITY_LABELS,
  INQUIRY_STATUS,
  INQUIRY_STATUS_LABELS,
} from '@/shared/constants/enums'

export function InquiryStatus({ status }) {
  return (
    <StateText tone={status === INQUIRY_STATUS.DONE ? 'success' : 'warning'}>{INQUIRY_STATUS_LABELS[status]}</StateText>
  )
}

// 급한 문의만 눈에 띄면 된다. 나머지까지 색을 칠하면 급한 것이 묻힌다.
export function InquiryPriority({ priority }) {
  return (
    <span className={priority === INQUIRY_PRIORITY.HIGH ? 'font-semibold text-rose-700' : undefined}>
      {INQUIRY_PRIORITY_LABELS[priority]}
    </span>
  )
}
