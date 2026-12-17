import { Link } from 'react-router-dom'
import DataTable from '@/components/ui/DataTable'
import { dayLabel } from '@/shared/lib/dateLabel'
import { InquiryPriority, InquiryStatus } from './InquiryLabels'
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
  { key: 'priority', header: '중요도', render: (inquiry) => <InquiryPriority priority={inquiry.priority} /> },
  { key: 'author', header: '보낸 사람', render: (inquiry) => personLabel(inquiry.author) ?? noOne },
  { key: 'assignee', header: '담당자', render: (inquiry) => personLabel(inquiry.assignee) ?? noOne },
  {
    key: 'createdAt',
    header: '보낸 날',
    className: 'tabular-nums',
    render: (inquiry) => dayLabel(inquiry.createdAt),
  },
]

export default function InquiryTable({ inquiries, loading, emptyState }) {
  return (
    <DataTable
      columns={COLUMNS}
      rows={inquiries}
      rowKey="inquiryId"
      loading={loading}
      emptyState={emptyState}
      tableClassName="min-w-[720px]"
    />
  )
}
