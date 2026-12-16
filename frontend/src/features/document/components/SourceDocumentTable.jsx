import { Link } from 'react-router-dom'
import { Check, CircleAlert, CircleMinus, Clock, History } from 'lucide-react'
import DataTable from '@/components/ui/DataTable'
import SpaceName from '@/components/ui/SpaceName'
import { cn } from '@/shared/lib/cn'
import { dayLabel } from '@/shared/lib/dateLabel'
import { fileSizeLabel, splitFileName } from '@/shared/lib/fileLabel'
import { uploadStateOf } from '../uploadState'

const STATE_STYLE = {
  success: { icon: Check, className: 'text-emerald-700' },
  info: { icon: History, className: 'text-slate-700' },
  warning: { icon: Clock, className: 'text-amber-700' },
  danger: { icon: CircleAlert, className: 'text-rose-700' },
  neutral: { icon: CircleMinus, className: 'text-slate-500' },
}

// 원본 문서 목록. 파일 이름을 누르면 상세로, 관련 위키를 누르면 그 위키로 간다.
export default function SourceDocumentTable({ documents, loading, emptyState }) {
  return (
    <DataTable
      columns={COLUMNS}
      rows={documents}
      rowKey="documentId"
      loading={loading}
      emptyState={emptyState}
      tableClassName="min-w-[720px]"
    />
  )
}

const COLUMNS = [
  {
    key: 'originalFileName',
    header: '파일',
    className: 'w-full max-w-0 py-2',
    render: (document) => <FileCell document={document} />,
  },
  { key: 'documentCategoryName', header: '카테고리', render: (document) => document.documentCategoryName ?? '없음' },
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
  { key: 'status', header: '상태', render: (document) => <StateCell document={document} /> },
  { key: 'wiki', header: '관련 위키', render: (document) => <WikiCell wikis={document.relatedWikis ?? []} /> },
]

function FileCell({ document }) {
  const { name, extension } = splitFileName(document.originalFileName)
  const nameClass = 'block truncate font-semibold text-slate-900'
  return (
    <div className="flex min-w-0 items-center gap-2.5">
      <span
        aria-hidden="true"
        className="grid h-[22px] w-[38px] shrink-0 place-items-center rounded border border-slate-300 bg-white text-[0.6875rem] font-bold text-slate-600"
      >
        {extension.slice(0, 4) || '파일'}
      </span>
      <div className="min-w-0">
        {document.status === 'deleting' ? (
          <span className={nameClass} title={document.originalFileName}>
            {name}
          </span>
        ) : (
          <Link
            to={`/admin/documents/source/${document.documentId}`}
            title={document.originalFileName}
            className={cn(nameClass, 'focus-ring rounded-sm hover:text-primary-700 hover:underline')}
          >
            {name}
          </Link>
        )}
        <span className="block text-xs text-slate-500">
          {fileSizeLabel(document.fileSize)}
          {document.versionNo > 1 && `, ${document.versionNo}번째 버전`}
        </span>
      </div>
    </div>
  )
}

function StateCell({ document }) {
  const state = uploadStateOf(document)
  const { icon: Icon, className } = STATE_STYLE[state.tone] ?? STATE_STYLE.neutral
  return (
    <span
      title={document.failureReason ?? state.detail ?? undefined}
      className={cn('flex items-center gap-1.5 text-[0.8125rem] font-semibold', className)}
    >
      <Icon className="size-4 shrink-0" />
      {state.label}
    </span>
  )
}

function WikiCell({ wikis }) {
  if (!wikis.length) return <span className="text-slate-500">없음</span>
  const [first, ...rest] = wikis
  return (
    <span className="flex items-center gap-1.5" title={wikis.map((wiki) => wiki.title).join(', ')}>
      <Link
        to={`/wiki/${first.wikiId}`}
        className="focus-ring max-w-40 truncate rounded-sm font-semibold text-primary-700 hover:underline"
      >
        {first.title}
      </Link>
      {rest.length > 0 && <span className="text-xs text-slate-500">외 {rest.length}개</span>}
    </span>
  )
}
