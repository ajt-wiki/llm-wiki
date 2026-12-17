import Button from '@/components/ui/Button'
import DataTable from '@/components/ui/DataTable'
import SpaceName from '@/components/ui/SpaceName'
import StateText from '@/components/ui/StateText'
import { DOCUMENT_APPROVAL } from '@/shared/constants/enums'
import { dayLabel } from '@/shared/lib/dateLabel'
import { uploadStateOf } from '../uploadState'
import CategoryName from './CategoryName'
import FileCell from './FileCell'
import RelatedWikiCell from './RelatedWikiCell'

const isApproved = (document) => document.approvalStatus === DOCUMENT_APPROVAL.APPROVED

// 내가 올린 자료. 승인 전에는 올린 사람이 바꾸거나 거둘 수 있고, 승인된 뒤에는 어느 위키가 되었는지 보여 준다.
export default function MyDocumentTable({ documents, loading, emptyState, canManageSpace, onReplace, onWithdraw }) {
  const columns = [
    {
      key: 'originalFileName',
      header: '파일',
      className: 'cell-fill py-2',
      render: (document) => (
        <FileCell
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
      key: 'documentCategoryName',
      header: '카테고리',
      render: (document) => <CategoryName name={document.documentCategoryName} />,
    },
    {
      key: 'space',
      header: '공간',
      render: (document) => (
        <SpaceName scopeKey={document.scopeKey} name={document.spaceName ?? '없음'} className="max-w-36" />
      ),
    },
    {
      key: 'uploadedAt',
      header: '올린 날',
      className: 'tabular-nums',
      render: (document) => dayLabel(document.uploadedAt),
    },
    {
      key: 'status',
      header: '상태',
      render: (document) => {
        const state = uploadStateOf(document)
        return (
          <div>
            <StateText tone={state.tone}>{state.label}</StateText>
            {/* 반려 이유는 잘리면 무엇을 고쳐야 할지 알 수 없어 줄을 바꿔 모두 보여 준다. */}
            {document.approvalStatus === DOCUMENT_APPROVAL.REJECTED && state.detail && (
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
      rows={documents}
      rowKey="documentId"
      loading={loading}
      emptyState={emptyState}
      tableClassName="min-w-[860px]"
    />
  )
}
