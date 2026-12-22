import { useState } from 'react'
import { Download, RotateCcw } from 'lucide-react'
import { ConfirmDialog, useToast } from '@/components/ui'
import LoadError from '@/components/ui/LoadError'
import { dayLabel } from '@/shared/lib/dateLabel'
import { fetchDocumentFile } from '../api'
import { useChangeKeepAllVersions, useDocumentVersions, useRestoreDocumentVersion } from '../queries'

// 자료의 버전 기록. 교체하거나 되돌리면 앞에 하나씩 쌓인다.
// 되돌리면 위키까지 바뀌므로 공간 관리자에게만 되돌리기를 보여 준다.
export default function DocumentVersionHistory({ documentId, canManage, onRestoreStarted }) {
  const toast = useToast()
  const { data, isError, error, refetch } = useDocumentVersions(documentId)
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
      toast.error(error?.message ?? '파일을 내려받지 못했습니다.')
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
    <section>
      <h2 className="mb-2 text-sm font-bold text-slate-900">버전 기록</h2>
      {data && (
        <KeepAllSetting
          keepCount={data.keepCount}
          keepAll={keepAllMutation.isPending ? keepAllMutation.variables : data.keepAllVersions}
          disabled={keepAllMutation.isPending}
          onChange={canManage ? changeKeepAll : undefined}
        />
      )}
      {!data && isError ? (
        <LoadError compact error={error} onRetry={refetch} title="버전 기록을 불러오지 못했습니다." />
      ) : (
        <VersionList versions={data?.items ?? []} onDownload={download} onRestore={canManage ? setRestoring : undefined} />
      )}
      <ConfirmDialog
        open={Boolean(restoring)}
        onClose={() => setRestoring(null)}
        onConfirm={restore}
        loading={restoreMutation.isPending}
        title={`${restoring?.versionNo}번째 버전으로 되돌릴까요?`}
        description={`「${restoring?.originalFileName}」 파일에 맞춰 AI가 위키를 고칩니다. 지금 파일도 버전 기록에 남습니다.`}
        confirmLabel="되돌리기"
      />
    </section>
  )
}

// 회사 보관 설정에서 이 자료만 빼는 스위치. 바꿀 수 없는 사람에게는 어떻게 보관하는지만 알려 준다.
export function KeepAllSetting({ keepCount, keepAll, disabled, onChange }) {
  const rule = keepAll
    ? '모든 버전을 보관합니다.'
    : keepCount != null && `바뀐 지 오래된 파일은 최근 ${keepCount}개까지 남깁니다.`

  if (!onChange) return rule ? <p className="mb-2 text-xs leading-5 text-slate-600">{rule}</p> : null
  return (
    <label className="mb-3 flex cursor-pointer items-start gap-2">
      <input
        type="checkbox"
        className="mt-0.5 size-4 shrink-0 accent-primary-600"
        checked={keepAll}
        disabled={disabled}
        onChange={(event) => onChange(event.target.checked)}
      />
      <span>
        <span className="block text-sm font-medium text-slate-900">모든 버전 보관</span>
        <span className="block text-xs leading-5 break-keep text-slate-600">
          {keepAll || !rule ? '회사 보관 설정이 바뀌어도 이 자료의 옛 파일은 지우지 않습니다.' : rule}
        </span>
      </span>
    </label>
  )
}

export function VersionList({ versions, onDownload, onRestore }) {
  return (
    <ul className="divide-y divide-slate-200 border-y border-slate-200">
      {versions.map((version) => (
        <li key={version.versionNo} className="flex items-center gap-2 py-2">
          <div className="min-w-0 flex-1">
            <p className="truncate text-sm text-slate-900" title={version.originalFileName}>
              <span className="font-semibold">{version.versionNo}번째</span>
              {version.current && <span className="ml-1.5 text-xs font-semibold text-emerald-700">지금 쓰는 파일</span>}
            </p>
            <p className="truncate text-xs text-slate-600">
              {version.originalFileName}, {version.uploadedBy?.name ?? '알 수 없음'}, {dayLabel(version.uploadedAt)}
            </p>
          </div>
          {version.fileRemoved ? (
            <span className="shrink-0 text-xs text-slate-500" title="보관 설정에 따라 파일을 지웠습니다. 기록만 남아 있습니다.">
              파일 정리됨
            </span>
          ) : (
            <span className="flex shrink-0">
              {onRestore && !version.current && (
                <IconButton
                  label={`${version.versionNo}번째 버전으로 되돌리기`}
                  icon={RotateCcw}
                  onClick={() => onRestore(version)}
                />
              )}
              <IconButton
                label={`${version.versionNo}번째 버전 내려받기`}
                icon={Download}
                onClick={() => onDownload(version)}
              />
            </span>
          )}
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
      className="focus-ring grid size-8 place-items-center rounded-lg text-slate-500 hover:bg-slate-100 hover:text-slate-900"
    >
      <Icon className="size-4" />
    </button>
  )
}
