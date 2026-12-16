import { FileText } from 'lucide-react'
import { DataTable, Badge } from '@/components/ui'
import { QueueCategorySelect, QueueScheduleScopeButton, QueueSpaceSelect } from './QueueDocumentFields'
import SimilarDocumentNotice from './SimilarDocumentNotice'

// shared/constants/enums.js의 DOCUMENT_STATUS에는 라벨 맵이 없어(CANCELLED 값도 없음) 이 파일에서만 사용한다.
const STATUS_LABEL = {
  uploaded: '업로드 완료',
  parsing: '파싱 중',
  processing: '처리 중',
  deleting: '삭제 중',
  completed: '처리 완료',
  failed: '실패',
  cancelled: '취소',
}

function formatFileSize(bytes) {
  if (!bytes && bytes !== 0) return '-'
  const mb = bytes / (1024 * 1024)
  return mb >= 1 ? `${mb.toFixed(1)}MB` : `${Math.max(1, Math.round(bytes / 1024))}KB`
}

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
// renderAction 으로 마지막 칸(목록에서 지우기)을 받는다.
export default function DocumentTable({ documents, loading, emptyState, renderAction, onQueueMetadataChange }) {
  const fileColumn = {
    key: 'originalFileName',
    header: '파일명',
    render: (doc) => (
      <div className="flex min-w-0 items-center gap-3 overflow-hidden">
        <span className="flex size-8 shrink-0 items-center justify-center rounded-lg bg-primary-50 text-primary-500">
          <FileText className="size-4" />
        </span>
        <div className="min-w-0 flex-1 overflow-hidden">
          <p className="block truncate font-semibold text-slate-800" title={doc.originalFileName}>
            {doc.originalFileName}
          </p>
          <p className="text-xs text-slate-400">{formatFileSize(doc.fileSize)}</p>
        </div>
      </div>
    ),
  }

  const columns = [
    {
      ...fileColumn,
      render: (doc) => (
        <>
          {fileColumn.render(doc)}
          {!doc.previewOnly && <SimilarDocumentNotice document={doc} />}
        </>
      ),
      className: 'w-[30%] max-w-0',
      headerClassName: 'w-[30%]',
    },
    {
      key: 'type',
      header: '종류',
      className: 'w-[10%]',
      headerClassName: 'w-[10%]',
      render: (doc) => (
        <span className="rounded-lg bg-slate-100 px-2.5 py-1 text-xs font-medium text-slate-600">
          {getDocumentType(doc)}
        </span>
      ),
    },
    {
      key: 'space',
      header: '공간',
      className: 'w-[22%]',
      headerClassName: 'w-[22%]',
      render: (doc) => (
        <div className="flex">
          {doc.uploadKind === 'schedule' ? (
            <QueueScheduleScopeButton
              item={doc}
              onApplied={(changes) => onQueueMetadataChange?.(doc.documentId, changes)}
            />
          ) : (
            <QueueSpaceSelect
              item={doc}
              onApplied={(changes) => onQueueMetadataChange?.(doc.documentId, changes)}
            />
          )}
        </div>
      ),
    },
    {
      key: 'documentCategoryName',
      header: '카테고리',
      className: 'w-[22%]',
      headerClassName: 'w-[22%]',
      // 일정 파일은 카테고리 개념이 없어 읽기 전용 '기본 카테고리' 배지로 표시한다(S15P11B106-257).
      // 문서 파일은 기존처럼 카테고리를 직접 선택한다.
      render: (doc) =>
        doc.uploadKind === 'schedule' ? (
          <Badge tone="neutral" className="whitespace-nowrap">
            기본 카테고리
          </Badge>
        ) : (
          <QueueCategorySelect
            item={doc}
            onApplied={(changes) => onQueueMetadataChange?.(doc.documentId, changes)}
          />
        ),
    },
    {
      key: 'status',
      header: '상태',
      className: 'w-[11%]',
      headerClassName: 'w-[11%]',
      render: (doc) => (
        <Badge tone="success" className="whitespace-nowrap">
          {STATUS_LABEL[doc.status] ?? '업로드 완료'}
        </Badge>
      ),
    },
    ...(renderAction
      ? [{
          key: 'actions',
          header: '',
          className: 'w-[5%]',
          headerClassName: 'w-[5%]',
          render: renderAction,
        }]
      : []),
  ]

  // 퍼센트 너비 + table-fixed라 표가 컨테이너를 절대 넘지 않는다. min-w가 없으면
  // 창을 줄일 때 가로 스크롤 대신 열이 계속 찌그러져 파일명·드롭다운이 잘린다.
  return (
    <DataTable
      columns={columns}
      rows={documents}
      rowKey="documentId"
      loading={loading}
      emptyState={emptyState}
      tableClassName="table-fixed min-w-[860px]"
    />
  )
}
