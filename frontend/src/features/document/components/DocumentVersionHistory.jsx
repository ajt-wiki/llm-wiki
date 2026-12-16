import { useState } from 'react'
import { Download, RotateCcw } from 'lucide-react'
import { Badge, Button, Modal, useToast } from '@/components/ui'
import { fetchDocumentFile } from '../api'
import { useChangeKeepAllVersions, useDocumentVersions, useRestoreDocumentVersion } from '../queries'

function formatDate(iso) {
  if (!iso) return '-'
  return new Date(iso).toLocaleDateString('ko-KR', { dateStyle: 'medium' })
}

// 자료의 버전 기록. 교체하거나 되돌리면 앞에 하나씩 쌓인다.
// 되돌리면 위키까지 바뀌므로 공간 관리자에게만 되돌리기를 보여 준다.
export default function DocumentVersionHistory({ documentId, canManage, onRestoreStarted }) {
  const toast = useToast()
  const { data } = useDocumentVersions(documentId)
  const keepAllMutation = useChangeKeepAllVersions(documentId)
  const restoreMutation = useRestoreDocumentVersion(documentId)
  const [restoring, setRestoring] = useState(null)

  async function download(version) {
    try {
      const { blob, fileName } = await fetchDocumentFile(documentId, version.current ? undefined : version.versionNo)
      const url = URL.createObjectURL(blob)
      const anchor = document.createElement('a')
      anchor.href = url
      anchor.download = fileName ?? version.originalFileName
      anchor.click()
      URL.revokeObjectURL(url)
    } catch (error) {
      toast.error(error?.message ?? '다운로드에 실패했습니다.')
    }
  }

  function restore() {
    restoreMutation.mutate(restoring.versionNo, {
      onSuccess: (result) => {
        toast.success(`${restoring.versionNo}번째 버전으로 되돌리는 작업을 시작했습니다.`)
        setRestoring(null)
        onRestoreStarted?.(result)
      },
      onError: (error) => {
        toast.error(error?.message ?? '되돌리지 못했습니다.')
        setRestoring(null)
      },
    })
  }

  function changeKeepAll(keepAll) {
    keepAllMutation.mutate(keepAll, {
      onSuccess: () => toast.success(keepAll ? '이 자료는 모든 버전을 보관합니다.' : '회사 보관 설정을 따릅니다.'),
      onError: (error) => toast.error(error?.message ?? '바꾸지 못했습니다.'),
    })
  }

  return (
    <div className="rounded-2xl border border-slate-200 bg-white p-5">
      <h2 className="mb-4 font-bold text-slate-800">버전 기록</h2>
      {data && (
        <KeepAllSetting
          keepCount={data.keepCount}
          keepAll={keepAllMutation.isPending ? keepAllMutation.variables : data.keepAllVersions}
          disabled={keepAllMutation.isPending}
          onChange={canManage ? changeKeepAll : undefined}
        />
      )}
      <VersionList versions={data?.items ?? []} onDownload={download} onRestore={canManage ? setRestoring : undefined} />
      <Modal
        open={Boolean(restoring)}
        onClose={() => !restoreMutation.isPending && setRestoring(null)}
        title={`${restoring?.versionNo}번째 버전으로 되돌릴까요?`}
        footer={
          <>
            <Button variant="outline" onClick={() => setRestoring(null)} disabled={restoreMutation.isPending}>
              취소
            </Button>
            <Button variant="primary" onClick={restore} loading={restoreMutation.isPending}>
              되돌리기
            </Button>
          </>
        }
      >
        <p className="text-sm leading-6 text-slate-600">
          「{restoring?.originalFileName}」을 새 버전으로 다시 올리고, AI가 위키를 그 내용에 맞춥니다. 지금 파일도
          버전 기록에 남습니다.
        </p>
      </Modal>
    </div>
  )
}

// 회사 보관 설정에서 이 자료만 빼는 스위치. 바꿀 수 없는 사람에게는 어떻게 보관하는지만 알려 준다.
export function KeepAllSetting({ keepCount, keepAll, disabled, onChange }) {
  const rule = keepAll
    ? '모든 버전을 보관합니다.'
    : keepCount != null && `바뀐 지 오래된 파일은 최근 ${keepCount}개까지 남깁니다.`

  if (!onChange) return rule ? <p className="mb-3 text-xs leading-5 text-slate-400">{rule}</p> : null
  return (
    <label className="mb-3 flex cursor-pointer items-start gap-2">
      <input
        type="checkbox"
        className="mt-0.5 size-4 accent-primary-600"
        checked={keepAll}
        disabled={disabled}
        onChange={(event) => onChange(event.target.checked)}
      />
      <span>
        <span className="block text-sm font-semibold text-slate-700">모든 버전 보관</span>
        <span className="block text-xs leading-5 break-keep text-slate-400">
          {keepAll || !rule ? '회사 보관 설정이 바뀌어도 이 자료의 옛 파일은 지우지 않습니다.' : rule}
        </span>
      </span>
    </label>
  )
}

export function VersionList({ versions, onDownload, onRestore }) {
  return (
    <ul className="space-y-2">
      {versions.map((version) => (
        <li key={version.versionNo} className="rounded-xl bg-slate-50 px-3 py-2.5">
          <div className="flex items-center gap-2">
            <span className="shrink-0 text-xs font-bold text-slate-500">{version.versionNo}번째</span>
            <span className="min-w-0 flex-1 truncate text-sm font-semibold text-slate-700" title={version.originalFileName}>
              {version.originalFileName}
            </span>
            {version.current && <Badge tone="success">지금</Badge>}
          </div>
          <div className="mt-1.5 flex items-center justify-between gap-2">
            <span className="truncate text-xs text-slate-400">
              {version.uploadedBy?.name ?? '알 수 없음'} · {formatDate(version.uploadedAt)}
            </span>
            {version.fileRemoved ? (
              <span className="shrink-0 text-xs text-slate-400" title="보관 설정에 따라 파일을 지웠습니다. 기록만 남아 있습니다.">
                파일 정리됨
              </span>
            ) : (
              <span className="flex shrink-0 gap-1">
                <IconButton label={`${version.versionNo}번째 버전 다운로드`} icon={Download} onClick={() => onDownload(version)} />
                {onRestore && !version.current && (
                  <IconButton
                    label={`${version.versionNo}번째 버전으로 되돌리기`}
                    icon={RotateCcw}
                    onClick={() => onRestore(version)}
                  />
                )}
              </span>
            )}
          </div>
        </li>
      ))}
    </ul>
  )
}

function IconButton({ label, icon: Icon, onClick }) {
  return (
    <button
      type="button"
      aria-label={label}
      title={label}
      onClick={onClick}
      className="focus-ring flex size-7 items-center justify-center rounded-lg text-slate-400 hover:bg-white hover:text-primary-600"
    >
      <Icon className="size-3.5" />
    </button>
  )
}
