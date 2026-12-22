import { Button } from '@/components/ui'
import DataTable from '@/components/ui/DataTable'
import { audienceLabel, whenLabel } from '@/features/schedule/scheduleView'

// AI가 파일에서 찾은 일정. 확인하고 승인해야 달력에 보인다.
export default function ScheduleDraftTable({ drafts, spaces, loading, emptyState, onOpen }) {
  const columns = [
    {
      key: 'title',
      header: '일정',
      className: 'cell-fill',
      render: (draft) => {
        // 파일 이름은 상세 응답에만 있다(ScheduleDetailResponse). 목록에서 모르면 적지 않는다.
        const fileName = draft.raw?.sourceDocument?.originalFileName
        return (
          <>
            <button
              type="button"
              data-row-link
              onClick={() => onOpen(draft)}
              title={draft.title}
              className="focus-ring block max-w-full truncate rounded-sm text-left font-semibold text-slate-900 hover:text-primary-700 hover:underline"
            >
              {draft.title}
            </button>
            {fileName && <p className="truncate text-xs text-slate-600">{fileName}</p>}
          </>
        )
      },
    },
    { key: 'when', header: '언제', className: 'tabular-nums', render: whenLabel },
    {
      key: 'location',
      header: '어디서',
      render: (draft) => draft.location || <span className="text-slate-500">미정</span>,
    },
    { key: 'audience', header: '누구에게', render: (draft) => audienceLabel(draft, spaces) },
    {
      key: 'actions',
      header: '',
      className: 'py-1.5',
      render: (draft) => (
        <Button size="sm" variant="outline" onClick={() => onOpen(draft)}>
          확인하기
        </Button>
      ),
    },
  ]
  return (
    <DataTable
      columns={columns}
      rows={drafts}
      rowKey="id"
      loading={loading}
      emptyState={emptyState}
      tableClassName="sm:min-w-[680px]"
      stackOnNarrow
    />
  )
}
