import DataTable from '@/components/ui/DataTable'
import SpaceName from '@/components/ui/SpaceName'
import StateText from '@/components/ui/StateText'
import { dayLabel } from '@/shared/lib/dateLabel'
import { failureText } from '../failureText'
import { uploadStateOf } from '../uploadState'
import CategoryName from './CategoryName'
import FileCell from './FileCell'
import RelatedWikiCell from './RelatedWikiCell'

// 원본 문서 목록. 파일 이름을 누르면 상세로, 관련 위키를 누르면 그 위키로 간다.
export default function SourceDocumentTable({ documents, loading, emptyState, error, onRetry }) {
  return (
    <DataTable
      columns={COLUMNS}
      rows={documents}
      rowKey="documentId"
      loading={loading}
      emptyState={emptyState}
      error={error}
      onRetry={onRetry}
      tableClassName="sm:min-w-[720px]"
      stackOnNarrow
    />
  )
}

const COLUMNS = [
  {
    key: 'originalFileName',
    header: '파일',
    className: 'cell-fill py-2',
    // 삭제하는 중인 자료를 다시 열어 또 지우지 못하게 한다.
    render: (document) => (
      <FileCell
        document={document}
        to={document.status === 'deleting' ? undefined : `/admin/documents/source/${document.documentId}`}
      />
    ),
  },
  { key: 'documentCategoryName', header: '카테고리', render: (document) => <CategoryName name={document.documentCategoryName} /> },
  {
    key: 'space',
    header: '공간',
    render: (document) => <SpaceName scopeKey={document.scopeKey} name={document.spaceName ?? '없음'} className="max-w-36" />,
  },
  {
    key: 'updatedAt',
    header: '바뀐 날',
    className: 'tabular-nums',
    render: (document) => dayLabel(document.updatedAt),
  },
  {
    key: 'status',
    header: '상태',
    render: (document) => {
      const state = uploadStateOf(document)
      return (
        <StateText tone={state.tone} title={document.failureReason ? failureText(document.failureReason) : (state.detail ?? undefined)}>
          {state.label}
        </StateText>
      )
    },
  },
  { key: 'wiki', header: '관련 위키', render: (document) => <RelatedWikiCell wikis={document.relatedWikis} /> },
]
