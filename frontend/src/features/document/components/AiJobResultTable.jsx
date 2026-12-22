import DataTable from '@/components/ui/DataTable'
import SpaceName from '@/components/ui/SpaceName'
import StateText from '@/components/ui/StateText'
import { dayTimeLabel } from '@/shared/lib/dateLabel'
import { affectedWikisFor, documentAction, resultFile } from '../aiJobResultPresentation'
import { DOC_STATUS_LABEL, DOC_STATUS_TONE } from '../status'
import AffectedWikiDisplay from './AffectedWikiDisplay'
import FileCell from './FileCell'

// 끝난 AI 작업. 자료 하나의 결과가 한 줄이고, 이름을 누르면 무엇이 바뀌었는지 본다.
// rows=[{ job, result }], docById=자료 상세
export default function AiJobResultTable({ rows, docById, loading, emptyState, error, onRetry, onOpen }) {
  const columns = [
    {
      key: 'file',
      header: '파일',
      className: 'cell-fill py-2',
      render: ({ job, result }) => {
        const document = docById[result.documentId]
        return (
          <FileCell
            document={resultFile(result, document)}
            onOpen={() => onOpen({ job, result })}
            detail={document ? undefined : '지워진 자료'}
          />
        )
      },
    },
    { key: 'action', header: '한 일', render: ({ result }) => documentAction(result.changeType).countLabel },
    {
      key: 'space',
      header: '공간',
      render: ({ result }) => {
        const document = docById[result.documentId]
        return document?.spaceName && <SpaceName scopeKey={document.scopeKey} name={document.spaceName} className="max-w-36" />
      },
    },
    {
      key: 'createdAt',
      header: '언제',
      className: 'tabular-nums',
      render: ({ job }) => dayTimeLabel(job.createdAt),
    },
    {
      key: 'status',
      header: '결과',
      render: ({ result }) => (
        <StateText tone={DOC_STATUS_TONE[result.status]}>{DOC_STATUS_LABEL[result.status] ?? result.status}</StateText>
      ),
    },
    {
      key: 'wikis',
      header: '바뀐 위키',
      className: 'max-w-56',
      render: ({ result }) => <AffectedWikiDisplay wikis={affectedWikisFor(result, docById[result.documentId])} />,
    },
  ]
  return (
    <DataTable
      columns={columns}
      rows={rows}
      rowKey={({ job, result }) => `${job.jobId}-${result.documentId}`}
      loading={loading}
      emptyState={emptyState}
      error={error}
      onRetry={onRetry}
      tableClassName="sm:min-w-[720px]"
      stackOnNarrow
    />
  )
}
