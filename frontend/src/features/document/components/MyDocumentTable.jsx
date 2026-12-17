import { ChevronRight } from 'lucide-react'
import Button from '@/components/ui/Button'
import DataTable from '@/components/ui/DataTable'
import SpaceName from '@/components/ui/SpaceName'
import StateText from '@/components/ui/StateText'
import { DOCUMENT_APPROVAL } from '@/shared/constants/enums'
import { dayLabel } from '@/shared/lib/dateLabel'
import { batchKeyOf, orderByBatch } from '../uploadBatches'
import { uploadStateOf } from '../uploadState'
import FileCell from './FileCell'
import RelatedWikiCell from './RelatedWikiCell'

const isApproved = (document) => document.approvalStatus === DOCUMENT_APPROVAL.APPROVED

const isDone = (document) => isApproved(document) && document.status === 'completed'

// 함께 올린 파일은 언제 어디에 올렸는지가 모두 같다. 줄마다 되풀이하지 않고 묶음마다 한 번만 적는다.
function UploadBatch({ document, count }) {
  return (
    <>
      <p className="text-slate-900 tabular-nums">
        <span className="font-semibold">{dayLabel(document.uploadedAt)}</span>
        {count > 1 && <span className="ml-2 text-xs text-slate-500">{count}개</span>}
      </p>
      <p className="mt-0.5 flex items-center gap-1 text-xs text-slate-600">
        <SpaceName scopeKey={document.scopeKey} name={document.spaceName ?? '없음'} className="max-w-28" />
        {document.documentCategoryName && (
          <>
            <ChevronRight className="size-3 shrink-0 text-slate-400" />
            <span className="max-w-24 truncate" title={document.documentCategoryName}>{document.documentCategoryName}</span>
          </>
        )}
      </p>
    </>
  )
}

// 내가 올린 자료. 승인 전에는 올린 사람이 바꾸거나 거둘 수 있고, 승인된 뒤에는 어느 위키가 되었는지 보여 준다.
export default function MyDocumentTable({ documents, loading, emptyState, canManageSpace, onReplace, onWithdraw }) {
  const columns = [
    {
      key: 'batch',
      header: '올린 날과 공간',
      group: true,
      className: 'w-60 min-w-52 py-2',
      render: (document, count) => <UploadBatch document={document} count={count} />,
    },
    {
      key: 'originalFileName',
      header: '파일',
      className: 'cell-file py-2',
      render: (document) => (
        <FileCell
          document={document}
          detail={document.versionNo > 1 ? `${document.versionNo}번째 버전` : ''}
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
      key: 'status',
      header: '상태',
      render: (document) => {
        const state = uploadStateOf(document)
        // 대부분은 끝난 자료다. 조용히 적어야 반려되거나 실패한 자료가 눈에 띈다.
        if (isDone(document)) return <span className="text-[0.8125rem] text-slate-500">{state.label}</span>
        return (
          <div>
            <StateText tone={state.tone}>{state.label}</StateText>
            {/* 반려 이유는 잘리면 무엇을 고쳐야 할지 알 수 없어 줄을 바꿔 모두 보여 준다.
                승인 대기는 묶음마다 줄줄이 같은 말이 되므로 적지 않는다. */}
            {state.tone === 'danger' && state.detail && (
              <p className="mt-0.5 w-44 text-xs leading-5 break-keep whitespace-normal text-slate-600">{state.detail}</p>
            )}
          </div>
        )
      },
    },
    {
      key: 'next',
      // 승인된 자료는 위키를, 그 전에는 할 수 있는 일을 보여 준다.
      header: '관련 위키, 할 일',
      render: (document) =>
        isApproved(document) ? (
          <RelatedWikiCell wikis={document.relatedWikis} />
        ) : (
          <div className="-my-1 flex gap-1">
            <Button size="sm" variant="outline" onClick={() => onReplace(document)}>
              {document.approvalStatus === DOCUMENT_APPROVAL.REJECTED ? '고쳐서 다시 올리기' : '파일 바꾸기'}
            </Button>
            <Button size="sm" variant="ghost" onClick={() => onWithdraw(document)}>
              거두기
            </Button>
          </div>
        ),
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
      tableClassName="min-w-[800px]"
    />
  )
}
