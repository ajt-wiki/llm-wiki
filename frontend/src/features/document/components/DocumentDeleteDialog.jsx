import { useEffect, useState } from 'react'
import { Modal, Button, useToast } from '@/components/ui'
import StepList from '@/components/ui/StepList'
import { failureText } from '../failureText'
import { useDeleteDocument } from '../queries'
import { useAiJobPolling } from '../hooks/useAiJobPolling'

// 삭제 확인 → 위키 반영 진행 → 완료.
// DELETE /documents/:id 는 202로 { deleted, reprocessRequired, jobId, ... }를 준다.
// reprocessRequired=true이고 jobId가 있을 때만 그 작업을 폴링하고, 재처리할 내용이 없으면
// (reprocessRequired=false, jobId=null, status=skipped) 그대로 삭제 완료로 처리한다.
export default function DocumentDeleteDialog({
  open,
  onClose,
  document,
  onDeletePreview,
  onBackground,
  onViewWiki,
  onGoToList,
}) {
  const toast = useToast()
  // 어느 문서의 삭제 작업인지 함께 들고 있는다. 다이얼로그는 부모에 계속 마운트된 상태로
  // open만 토글되므로, 문서가 바뀌었을 때 이전 작업의 완료 화면이 잠깐 보이는 것을 막는다.
  const [deletion, setDeletion] = useState(null) // { documentId, jobId }
  const deleteMutation = useDeleteDocument()
  const jobId =
    deletion && String(deletion.documentId) === String(document?.documentId) ? deletion.jobId : null
  const { job, isFinished } = useAiJobPolling(open ? jobId : null)

  // 다이얼로그가 열리고 닫힐 때 항상 확인 단계부터 시작한다.
  useEffect(() => {
    setDeletion(null)
  }, [open, document?.documentId])

  function handleDelete() {
    const documentId = document?.documentId
    if (document?.previewOnly) {
      onDeletePreview?.(documentId)
      return
    }
    deleteMutation.mutate(documentId, {
      onSuccess: (data) => {
        // 삭제 응답은 { deleted, reprocessRequired, jobId, scopeKey, status } 형태다.
        // S15P11B106-195: deleted 는 더 이상 항상 true 가 아니다 — 걷어낼 근거가 있으면
        // Wiki 정리가 끝난 뒤에 지우므로 이 시점에는 아직 문서가 살아 있다(status=deleting).
        if (data?.reprocessRequired && data.jobId) {
          setDeletion({ documentId, jobId: data.jobId })
          return
        }
        // 걷어낼 내용이 없어 즉시 지운 경우(deleted=true, jobId=null, status=skipped).
        if (!data?.deleted) {
          toast.error('지웠는지 확인하지 못했습니다. 목록을 새로 열어 확인해 주세요.')
          return
        }
        toast.success('자료를 지웠습니다.')
        onGoToList?.()
      },
      onError: (error) => {
        if (error?.status === 403) toast.error('이 자료를 지울 권한이 없습니다.')
        else toast.error('자료를 지우지 못했습니다.')
      },
    })
  }

  if (!open) return null

  if (jobId && isFinished) {
    return (
      <DeleteDoneDialog
        document={document}
        failureReason={job?.status === 'completed' ? null : job?.failureReason}
        onViewWiki={onViewWiki}
        onGoToList={onGoToList ?? onBackground ?? onClose}
        // S15P11B106-195: 걷어내기가 실패하면 문서와 원본 파일이 그대로 남는다.
        // 같은 삭제 요청을 다시 보내면 재시도된다 — 별도 재시도 API가 없다.
        //
        // 옛 jobId 를 먼저 지우지 않는다. 지우면 새 jobId 가 오기 전까지 이 화면이
        // 확인 단계("삭제할까요?")로 되돌아가 깜빡인다. 끝난 작업은 폴링도 멈춰 있어
        // 그대로 들고 있어도 부담이 없다 (useAiJobPolling).
        onRetry={handleDelete}
        retrying={deleteMutation.isPending}
      />
    )
  }

  if (jobId) {
    return (
      <DeleteProgressDialog
        document={document}
        onBackground={onBackground ?? onClose}
      />
    )
  }

  const wikis = document?.relatedWikis ?? []
  return (
    <Modal
      open
      onClose={onClose}
      size="md"
      title="이 자료를 지울까요?"
      footer={
        <>
          <Button variant="outline" onClick={onClose}>
            취소
          </Button>
          <Button variant="danger" onClick={handleDelete} loading={deleteMutation.isPending}>
            지우기
          </Button>
        </>
      }
    >
      <p className="text-sm font-semibold break-words text-slate-900">{document?.originalFileName}</p>
      <p className="mt-2 text-sm leading-6 break-keep text-slate-600">
        {wikis.length > 0 &&
          `AI가 「${wikis[0].title}」${wikis.length > 1 ? ` 외 ${wikis.length - 1}개` : ''} 위키에서 이 자료로 쓴 내용을 먼저 걷어냅니다. 1~2분 걸릴 수 있습니다. `}
        {keepsInTrash(document)
          ? '지운 자료는 30일 동안 「지운 자료」에서 되살릴 수 있습니다.'
          : '승인 전 자료라 바로 지워지고 되돌릴 수 없습니다.'}
      </p>
    </Modal>
  )
}

// 공간에 들어간(승인된) 자료만 「지운 자료」에 남는다. 서버 DocumentManagementService.keepsInTrash 와 같다.
function keepsInTrash(document) {
  return Boolean(document?.documentCategoryId) && (document?.approvalStatus ?? 'approved') === 'approved'
}

function DeleteProgressDialog({ document, onBackground }) {
  return (
    <Modal
      open
      size="md"
      onClose={onBackground}
      closeOnOverlay={false}
      title="위키에서 이 자료의 내용을 걷어내고 있습니다"
      description="창을 닫아도 계속됩니다. 중간에 멈출 수는 없습니다."
      footer={
        <Button variant="outline" onClick={onBackground}>
          닫기
        </Button>
      }
    >
      <StepList
        steps={[
          { label: `이 자료를 쓴 위키 ${document?.relatedWikis?.length ?? 0}개 찾기`, status: 'completed' },
          { label: '위키 내용 정리', status: 'processing' },
          { label: '「지운 자료」로 옮기기', status: 'waiting' },
        ]}
      />
    </Modal>
  )
}

// 원본은 위키 정리가 끝난 뒤에만 「지운 자료」로 간다(S15P11B106-195). 실패했으면 자료는 아직 그대로 있다.
function DeleteDoneDialog({ document, failureReason, onViewWiki, onGoToList, onRetry, retrying }) {
  const wikis = document?.relatedWikis ?? []
  return (
    <Modal
      open
      size="md"
      onClose={onGoToList}
      closeOnOverlay={false}
      title={failureReason ? '자료를 지우지 못했습니다' : '자료를 지웠습니다'}
      description={
        failureReason ? failureText(failureReason) : `${document?.originalFileName ?? ''} · 30일 동안 「지운 자료」에서 되살릴 수 있습니다.`
      }
      footer={
        <>
          <Button variant={failureReason ? 'outline' : 'primary'} onClick={onGoToList}>
            목록으로
          </Button>
          {failureReason && (
            <Button variant="danger" onClick={onRetry} loading={retrying}>
              다시 지우기
            </Button>
          )}
        </>
      }
    >
      {failureReason ? (
        <p className="text-sm text-slate-600">파일은 그대로 있습니다. 다시 지울 수 있습니다.</p>
      ) : (
        wikis.length > 0 && (
          <>
            <h3 className="text-sm font-bold text-slate-900">내용을 걷어낸 위키</h3>
            <ul className="mt-2 divide-y divide-slate-200 border-y border-slate-200 text-sm">
              {wikis.map((wiki) => (
                <li key={wiki.wikiId}>
                  <button
                    type="button"
                    onClick={() => onViewWiki?.(wiki.wikiId)}
                    className="focus-ring block w-full truncate rounded-sm py-2 text-left font-semibold text-primary-700 hover:underline"
                  >
                    {wiki.title}
                  </button>
                </li>
              ))}
            </ul>
          </>
        )
      )}
    </Modal>
  )
}
