import { useEffect, useState } from 'react'
import { useNavigate, useParams } from 'react-router-dom'
import { Button, DataTable, Spinner } from '@/components/ui'
import { useAiJob, useStartAiJob } from '../queries'
import { useDocumentDetails } from '../hooks/useDocumentDetails'
import AiJobStartDialog from '../components/AiJobStartDialog'

const TERMINAL_STATUSES = new Set(['completed', 'failed', 'cancelled'])

// Figma 4-2R / 4-3R — AI 작업 대기. 작업(jobId)에 담긴 문서를 처리 순서대로 보여준다.
// 작업에 들어간 문서는 공간을 옮길 수 없다(서버가 막는다). 옮기려면 작업이 끝난 뒤에 한다.
export default function AiJobQueuePage() {
  const { jobId } = useParams()
  const navigate = useNavigate()
  const [startOpen, setStartOpen] = useState(false)
  const { data: job, isLoading } = useAiJob(jobId)
  const startAiJob = useStartAiJob()

  // 이미 종료된 작업으로 대기 라우트에 진입하면 요약으로 보낸다(document-state.md 규칙).
  // 처리 중(processing)에는 튕기지 않는다 — 다른 관리자가 먼저 시작했거나 이 화면의 시작 요청이
  // 반영된 직후일 수 있어서다. 진행 화면 이동은 "AI 작업 시작" 버튼이 담당한다.
  useEffect(() => {
    if (job && TERMINAL_STATUSES.has(job.status)) {
      navigate(`/admin/documents/jobs/${jobId}/summary`, { replace: true })
    }
  }, [job, jobId, navigate])

  const results = [...(job?.documentResults ?? [])].sort((a, b) => a.order - b.order)

  // 표시용 필드(파일명·카테고리·공간)는 작업 응답에 없으므로 문서 상세로 채운다.
  const docById = useDocumentDetails(results.map((r) => r.documentId))

  const loaded = results.length > 0 && results.every((r) => Boolean(docById[r.documentId]))

  // width 를 주면 표가 table-fixed 로 그려진다 — 문서마다 파일명 길이가 달라도 열이 흔들리지 않고,
  // 긴 파일명은 줄바꿈 대신 '…'로 줄어든다(전체 이름은 마우스를 올리면 보인다).
  const columns = [
    { key: 'order', header: '순서', width: '8%', render: (r) => r.order },
    { key: 'fileName', header: '파일명', width: '46%', render: (r) => docById[r.documentId]?.originalFileName ?? '…' },
    { key: 'category', header: '카테고리', width: '22%', render: (r) => docById[r.documentId]?.documentCategoryName ?? '-' },
    { key: 'space', header: '공간', width: '24%', render: (r) => docById[r.documentId]?.spaceName ?? '…' },
  ].map((column, index) => ({ ...column, align: index === 0 ? 'left' : 'center' }))

  if (isLoading) {
    return (
      <div className="flex justify-center py-16">
        <Spinner />
      </div>
    )
  }

  return (
    <section className="space-y-4">
      <div>
        <h1 className="text-2xl font-semibold">AI 작업 대기</h1>
        <p className="mt-1 text-sm text-slate-500">
          업로드된 문서는 순서대로 1건씩 처리됩니다.
        </p>
      </div>

      <DataTable columns={columns} rows={results} rowKey="documentId" headerAlign="center" />

      <div className="flex items-center justify-between">
        <span className="text-sm text-slate-500">
          {!loaded && '문서 정보를 불러오는 중입니다…'}
        </span>
        <Button variant="primary" onClick={() => setStartOpen(true)} disabled={!loaded}>
          AI 작업 시작
        </Button>
      </div>

      <AiJobStartDialog
        open={startOpen}
        documents={results.map((r) => docById[r.documentId]).filter(Boolean)}
        onClose={() => setStartOpen(false)}
        pending={startAiJob.isPending}
        onConfirm={() => {
          // 작업자를 깨우기만 한다. 이미 처리 중이어도 오류가 아니라 진행 화면으로 넘어간다.
          startAiJob.mutate(jobId, {
            onSuccess: () => {
              setStartOpen(false)
              navigate(`/admin/documents/jobs/${jobId}/progress`)
            },
          })
        }}
      />
    </section>
  )
}
