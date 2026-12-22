import DataTable from '@/components/ui/DataTable'
import FileCell from './FileCell'
import { QueueCategorySelect, QueueScheduleScopeButton, QueueSpaceSelect } from './QueueDocumentFields'
import SimilarDocumentNotice from './SimilarDocumentNotice'

function getDocumentType(doc) {
  // 어느 카드로 올렸는지가 정답이다. 확장자만 보면 PDF로 올린 일정 파일이 「문서」로 뜬다.
  // uploadKind는 아직 서버에 없는 일정 대기 항목에만 있어, 없으면 확장자로 추정한다.
  if (doc.uploadKind === 'schedule') return '일정'
  if (doc.uploadKind === 'document') return '문서'
  const extension = doc.originalFileName?.split('.').pop()?.toLowerCase()
  if (extension === 'csv' || extension === 'xlsx' || extension === 'xls') return '일정'
  return '문서'
}

// 업로드 화면의 대기 목록. 공간과 카테고리를 줄마다 정한다.
// renderAction 으로 마지막 칸(목록에서 빼기)을 받는다.
export default function DocumentTable({ documents, loading, emptyState, error, onRetry, renderAction, onQueueMetadataChange }) {
  const columns = [
    {
      key: 'originalFileName',
      header: '파일',
      className: 'cell-fill py-2',
      render: (doc) => (
        <>
          <FileCell document={doc} />
          {!doc.previewOnly && (
            <div className="pl-12">
              <SimilarDocumentNotice document={doc} />
            </div>
          )}
        </>
      ),
    },
    { key: 'type', header: '종류', render: getDocumentType },
    {
      key: 'space',
      header: '공간',
      className: 'min-w-44 py-1.5',
      render: (doc) => {
        const Field = doc.uploadKind === 'schedule' ? QueueScheduleScopeButton : QueueSpaceSelect
        return <Field item={doc} onApplied={(changes) => onQueueMetadataChange?.(doc.documentId, changes)} />
      },
    },
    {
      key: 'documentCategoryName',
      header: '카테고리',
      className: 'min-w-44 py-1.5',
      // 일정 파일에는 카테고리가 없다(S15P11B106-257).
      render: (doc) =>
        doc.uploadKind === 'schedule' ? (
          <span className="text-slate-500">없음</span>
        ) : (
          <QueueCategorySelect
            item={doc}
            onApplied={(changes) => onQueueMetadataChange?.(doc.documentId, changes)}
          />
        ),
    },
    ...(renderAction ? [{ key: 'actions', header: '', className: 'py-1.5 pl-0', render: renderAction }] : []),
  ]

  return (
    <DataTable
      columns={columns}
      rows={documents}
      rowKey="documentId"
      loading={loading}
      emptyState={emptyState}
      error={error}
      onRetry={onRetry}
      tableClassName="sm:min-w-[760px]"
      stackOnNarrow
    />
  )
}
