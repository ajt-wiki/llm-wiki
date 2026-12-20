import { useState } from 'react'
import { FileText } from 'lucide-react'
import { cn } from '@/shared/lib/cn'
import WikiSourcePreviewModal from './WikiSourcePreviewModal'

// AI 답의 근거 위키가 기댄 원본 문서. 누르면 미리 보고 내려받는다 — 답이 맞는지 원문으로 바로 확인한다.
export default function SourceDocuments({ documents, className }) {
  const [preview, setPreview] = useState(null)
  if (!documents?.length) return null

  return (
    <>
      <ul aria-label="근거 원본 문서" className={cn('flex flex-wrap gap-1.5', className)}>
        {documents.map((document) => (
          <li key={document.documentId} className="max-w-full min-w-0">
            <button
              type="button"
              onClick={() => setPreview(document)}
              className="focus-ring inline-flex max-w-full items-center gap-1.5 rounded-md border border-slate-200 bg-white px-2 py-1 text-xs font-medium text-slate-700 transition-colors hover:border-primary-300 hover:text-primary-700"
            >
              <FileText className="size-3.5 shrink-0 text-slate-500" />
              <span className="truncate">{document.originalFileName}</span>
            </button>
          </li>
        ))}
      </ul>
      <WikiSourcePreviewModal open={Boolean(preview)} evidenceDocument={preview} onClose={() => setPreview(null)} />
    </>
  )
}
