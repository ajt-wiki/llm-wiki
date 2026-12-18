import StateText from '@/components/ui/StateText'
import { INQUIRY_STATUS, INQUIRY_STATUS_LABELS } from '@/shared/constants/enums'

export function InquiryStatus({ status }) {
  return (
    <StateText tone={status === INQUIRY_STATUS.DONE ? 'success' : 'warning'}>{INQUIRY_STATUS_LABELS[status]}</StateText>
  )
}
