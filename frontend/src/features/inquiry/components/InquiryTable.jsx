import { Link } from 'react-router-dom'
import DataTable from '@/components/ui/DataTable'
import { dayLabel } from '@/shared/lib/dateLabel'
import { InquiryStatus } from './InquiryLabels'
import { personLabel } from '../personLabel'

const noOne = <span className="text-slate-500">없음</span>

const COLUMNS = [
  {
    key: 'title',
    header: '문의',
    className: 'cell-fill truncate',
    render: (inquiry) => (
      <Link
        to={`/admin/inquiries/${inquiry.inquiryId}`}
        data-row-link
        title={inquiry.title}
        className="focus-ring rounded-sm font-semibold text-slate-900 hover:text-primary-700 hover:underline"
      >
        {inquiry.title}
      </Link>
    ),
  },
  { key: 'status', header: '상태', render: (inquiry) => <InquiryStatus status={inquiry.status} /> },
  { key: 'author', header: '보낸 사람', render: (inquiry) => personLabel(inquiry.author) ?? noOne },
  { key: 'assignee', header: '담당자', render: (inquiry) => personLabel(inquiry.assignee) ?? noOne },
  {
    key: 'createdAt',
    header: '보낸 날',
    className: 'tabular-nums',
    render: (inquiry) => dayLabel(inquiry.createdAt),
  },
]

// 한 가지 상태만 보는 탭에서는 줄마다 같은 말이 되므로 상태를 적지 않는다.
export default function InquiryTable({ inquiries, showStatus = false, loading, emptyState, error, onRetry }) {
  return (
    <DataTable
      columns={showStatus ? COLUMNS : COLUMNS.filter(({ key }) => key !== 'status')}
      rows={inquiries}
      rowKey="inquiryId"
      loading={loading}
      emptyState={emptyState}
      error={error}
      onRetry={onRetry}
      tableClassName="sm:min-w-[640px]"
      stackOnNarrow
    />
  )
}
