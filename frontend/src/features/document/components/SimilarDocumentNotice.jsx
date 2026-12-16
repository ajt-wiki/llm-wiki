import { useState } from 'react'
import { useToast } from '@/components/ui'
import { useMergeDocumentAsVersion, useSimilarDocuments } from '../queries'

// 올린 자료가 이미 있는 자료의 다른 버전으로 보이면 합칠지 묻는다.
// 이름으로 짐작한 것이라 서버가 알아서 합치지 않고 여기서 사람이 고른다.
export default function SimilarDocumentNotice({ document }) {
  const toast = useToast()
  const [dismissed, setDismissed] = useState(false)
  const mergeMutation = useMergeDocumentAsVersion()
  const { data: candidates = [] } = useSimilarDocuments(document.documentId, document.scopeKey, {
    enabled: Boolean(document.visibilityType),
  })
  const candidate = candidates[0]
  if (!candidate || dismissed) return null

  return (
    <SimilarDocumentMessage
      candidate={candidate}
      pending={mergeMutation.isPending}
      onDismiss={() => setDismissed(true)}
      onMerge={() =>
        mergeMutation.mutate(
          { documentId: candidate.documentId, uploadedDocumentId: document.documentId },
          {
            onSuccess: () => toast.success(`「${candidate.originalFileName}」의 새 버전으로 올리고 AI 작업을 시작했습니다.`),
            onError: (error) => toast.error(error?.message ?? '새 버전으로 합치지 못했습니다.'),
          },
        )
      }
    />
  )
}

export function SimilarDocumentMessage({ candidate, pending = false, onMerge, onDismiss }) {
  // 내용까지 같으면 합칠 것도 따로 둘 것도 없다. 대기 목록에서 지우면 된다.
  if (candidate.match === 'same_file') {
    return (
      <p className="mt-1 text-xs leading-5 whitespace-normal text-rose-600">
        「{candidate.originalFileName}」와 내용이 같은 파일입니다. 대기 목록에서 지워주세요.
      </p>
    )
  }
  return (
    <div className="mt-1 text-xs leading-5 whitespace-normal text-amber-700">
      「{candidate.originalFileName}」의 새 버전인가요?
      <span className="ml-1.5 inline-flex gap-2 font-semibold">
        <button type="button" disabled={pending} onClick={onMerge} className="focus-ring rounded underline">
          {pending ? '합치는 중' : '새 버전으로 올리기'}
        </button>
        <button type="button" disabled={pending} onClick={onDismiss} className="focus-ring rounded text-slate-500 underline">
          다른 자료
        </button>
      </span>
    </div>
  )
}
