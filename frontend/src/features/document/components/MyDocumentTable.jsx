import Button from '@/components/ui/Button'
import DataTable from '@/components/ui/DataTable'
import SpaceName from '@/components/ui/SpaceName'
import StateText from '@/components/ui/StateText'
import { DOCUMENT_APPROVAL } from '@/shared/constants/enums'
import { cn } from '@/shared/lib/cn'
import { dayLabel } from '@/shared/lib/dateLabel'
import { batchKeyOf, orderByBatch } from '../uploadBatches'
import { uploadStateOf } from '../uploadState'
import FileCell from './FileCell'
import RelatedWikiCell from './RelatedWikiCell'

const isApproved = (document) => document.approvalStatus === DOCUMENT_APPROVAL.APPROVED

// 다 된 자료는 만들어진 위키만 적는다. 상태까지 줄마다 적으면 손볼 자료가 묻힌다.
function Result({ document, onReplace, onWithdraw }) {
  const state = uploadStateOf(document)
  if (isApproved(document) && document.status === 'completed') {
    return document.relatedWikis?.length ? (
      <RelatedWikiCell wikis={document.relatedWikis} />
    ) : (
      <span className="text-slate-500">{state.label}</span>
    )
  }
  const rejected = document.approvalStatus === DOCUMENT_APPROVAL.REJECTED
  return (
    <div className="flex w-full flex-wrap items-center justify-between gap-x-3">
      <StateText tone={state.tone}>{state.label}</StateText>
      {/* 반려 이유는 잘리면 무엇을 고쳐야 할지 알 수 없어 줄을 바꿔 모두 보여 준다.
          승인 대기는 묶음마다 줄줄이 같은 말이 되므로 적지 않는다. */}
      {state.tone === 'danger' && state.detail && (
        <p className="mt-1 w-0 min-w-full text-xs leading-5 break-keep whitespace-normal text-slate-600 lg:order-last">
          {state.detail}
        </p>
      )}
      {!isApproved(document) && (
        <div className={cn('-mr-2 flex max-lg:mt-1 lg:-my-1', !rejected && 'max-lg:-ml-3')}>
          <Button size="sm" variant={rejected ? 'outline' : 'ghost'} onClick={() => onReplace(document)}>
            {rejected ? '고쳐서 다시 올리기' : '파일 바꾸기'}
          </Button>
          <Button size="sm" variant="ghost" onClick={() => onWithdraw(document)}>
            거두기
          </Button>
        </div>
      )}
    </div>
  )
}

// 내가 올린 자료. 함께 올린 파일은 올린 날과 공간, 카테고리가 모두 같아 묶음마다 한 번만 적는다.
// 승인 전에는 올린 사람이 바꾸거나 거둘 수 있고, 승인된 뒤에는 어느 위키가 되었는지 보여 준다.
export default function MyDocumentTable({
  documents,
  loading,
  emptyState,
  error,
  onRetry,
  canManageSpace,
  onReplace,
  onWithdraw,
}) {
  const columns = [
    {
      key: 'uploadedAt',
      header: '올린 날',
      group: true,
      className: 'w-32 whitespace-nowrap tabular-nums',
      render: (document, count) => (
        <>
          {dayLabel(document.uploadedAt)}
          {count > 1 && <span className="ml-2 text-xs text-slate-500">{count}개</span>}
        </>
      ),
    },
    {
      key: 'originalFileName',
      header: '파일',
      className: 'cell-file',
      // 휴대폰에서는 파일 이름을 줄 제목으로 두고 올린 날·공간·상태를 그 아래에 쌓는다.
      narrowTitle: true,
      render: (document) => (
        <FileCell
          inline
          document={document}
          // 원본 문서 상세는 그 공간의 관리자만 열 수 있다.
          to={
            isApproved(document) && canManageSpace(document.scopeKey)
              ? `/admin/documents/source/${document.documentId}`
              : undefined
          }
        />
      ),
    },
    {
      key: 'space',
      header: '공간',
      group: true,
      render: (document) => (
        <span className="flex items-center gap-1.5">
          <SpaceName scopeKey={document.scopeKey} name={document.spaceName ?? '없음'} className="max-w-32" />
          {document.documentCategoryName && (
            <span className="max-w-24 truncate text-xs text-slate-500 max-lg:hidden" title={document.documentCategoryName}>
              {document.documentCategoryName}
            </span>
          )}
        </span>
      ),
    },
    {
      key: 'result',
      header: '위키',
      render: (document) => <Result document={document} onReplace={onReplace} onWithdraw={onWithdraw} />,
    },
  ]

  return (
    <DataTable
      columns={columns}
      rows={orderByBatch(documents)}
      groupBy={batchKeyOf}
      rowKey="documentId"
      loading={loading}
      emptyState={emptyState}
      error={error}
      onRetry={onRetry}
      tableClassName="sm:min-w-[600px]"
      stackOnNarrow
    />
  )
}
