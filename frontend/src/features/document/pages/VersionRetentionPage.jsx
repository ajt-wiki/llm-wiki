import { useState } from 'react'
import { Button, ConfirmDialog, Input, Spinner, useToast } from '@/components/ui'
import SettingsSection from '@/components/layout/SettingsSection'
import LoadError from '@/components/ui/LoadError'
import { dayLabel } from '@/shared/lib/dateLabel'
import { formatBytes } from '@/shared/lib/formatBytes'
import RetentionPreview from '../components/RetentionPreview'
import { useChangeVersionRetention, useVersionRetention, useVersionRetentionPreview } from '../queries'

const DEFAULT_KEEP_COUNT = 10
const MAX_KEEP_COUNT = 100

// 옛 버전의 파일이 얼마나 쌓였는지 보고, 자료마다 몇 개까지 남길지 정한다. 회사에 하나뿐인 설정이다.
export default function VersionRetentionPage() {
  const { data: retention, isError, error, refetch } = useVersionRetention()

  if (!retention && isError) return <LoadError error={error} onRetry={refetch} title="설정을 불러오지 못했습니다." />
  if (!retention) {
    return (
      <div className="flex justify-center py-16">
        <Spinner />
      </div>
    )
  }
  return (
    <div>
      <SettingsSection title="옛 버전이 쓰는 용량" description="지금 쓰는 파일과 위키는 세지 않습니다.">
        <p className="flex items-baseline gap-2.5">
          <span className="text-2xl font-bold tracking-tight text-slate-900 tabular-nums">
            {formatBytes(retention.stored.bytes)}
          </span>
          <span className="text-sm text-slate-600">파일 {retention.stored.count.toLocaleString('ko-KR')}개</span>
        </p>
      </SettingsSection>
      {/* 저장한 값이 바뀌면 처음부터 다시 그린다. */}
      <RetentionForm key={String(retention.keepCount)} retention={retention} />
    </div>
  )
}

function RetentionForm({ retention }) {
  const toast = useToast()
  const [limited, setLimited] = useState(retention.keepCount != null)
  const [countText, setCountText] = useState(String(retention.keepCount ?? DEFAULT_KEEP_COUNT))
  const [confirming, setConfirming] = useState(false)
  const change = useChangeVersionRetention()

  const count = Number(countText)
  const valid = /^\d+$/.test(countText) && count >= 1 && count <= MAX_KEEP_COUNT
  const keepCount = limited ? count : null
  const { data: preview, isError, isFetching, refetch } = useVersionRetentionPreview(limited && valid ? count : null)
  const unchanged = keepCount === retention.keepCount
  // 얼마나 지워지는지 모르는 채로 저장하지 않는다.
  const ready = !limited || (valid && preview && !isError && !isFetching)

  // 미리보기를 본 뒤에도 자료가 바뀐다. 지우는 일이라 누를 때 다시 계산한 값으로 묻는다.
  async function submit() {
    if (!limited) return save()
    const { data: latest, isError: failed } = await refetch()
    if (failed) return toast.error('지울 양을 계산하지 못했습니다. 다시 시도해주세요.')
    if (latest.count > 0) setConfirming(true)
    else save()
  }

  function save() {
    change.mutate(keepCount, {
      onSuccess: () => toast.success(limited ? `옛 버전을 최근 ${count}개까지 남깁니다.` : '옛 버전을 모두 보관합니다.'),
      onError: (error) => toast.error(error?.message ?? '저장하지 못했습니다.'),
      onSettled: () => setConfirming(false),
    })
  }

  return (
    <SettingsSection title="옛 버전 보관" description="자료의 파일을 새것으로 바꾸면 앞의 파일이 옛 버전으로 남습니다.">
      <fieldset className="space-y-4">
        <legend className="sr-only">옛 버전 보관</legend>
        <Choice
          checked={!limited}
          onChange={() => setLimited(false)}
          title="모두 보관"
          description="파일을 바꿀 때마다 옛 파일이 계속 남습니다."
        />
        <Choice
          checked={limited}
          onChange={() => setLimited(true)}
          title="최근 것만 남기기"
          description="자료마다 옛 버전을 최근 것부터 세어 남깁니다. 지금 쓰는 파일은 세지 않습니다."
        />
      </fieldset>

      {limited && (
        <div className="mt-4 ml-7 space-y-3">
          <div className="w-40">
            <Input
              type="number"
              inputMode="numeric"
              min={1}
              max={MAX_KEEP_COUNT}
              label="남길 개수"
              value={countText}
              onChange={(event) => setCountText(event.target.value)}
              error={valid ? undefined : `1~${MAX_KEEP_COUNT} 사이로 적어주세요.`}
            />
          </div>
          {valid && <RetentionPreview preview={isFetching ? undefined : preview} isError={isError} />}
          <ul className="list-disc space-y-1 pl-4 text-sm leading-6 break-keep text-slate-600">
            <li>바뀐 지 {retention.minimumAgeDays}일이 안 된 파일은 개수를 넘어도 남깁니다.</li>
            <li>공간 관리자가 「모든 버전 보관」을 켠 자료는 지우지 않습니다.</li>
            <li>파일만 지웁니다. 누가 언제 바꿨는지는 버전 기록에 남습니다.</li>
          </ul>
        </div>
      )}

      <div className="mt-6 flex flex-wrap items-center gap-x-4 gap-y-2">
        <Button
          variant="primary"
          disabled={unchanged || !ready}
          loading={change.isPending}
          onClick={submit}
        >
          저장
        </Button>
        {retention.updatedByName && (
          <p className="text-sm text-slate-600">
            {retention.updatedByName} 님이 {dayLabel(retention.updatedAt)}에 정했습니다
          </p>
        )}
      </div>

      <ConfirmDialog
        open={confirming}
        onClose={() => setConfirming(false)}
        onConfirm={save}
        loading={change.isPending}
        tone="danger"
        title={`옛 파일 ${preview?.count ?? 0}개를 지울까요?`}
        description={`저장하면 하루 안에 ${formatBytes(preview?.bytes ?? 0)}를 지웁니다. 지운 파일은 되살릴 수 없습니다.`}
        confirmLabel="저장하고 지우기"
      />
    </SettingsSection>
  )
}

function Choice({ checked, onChange, title, description }) {
  return (
    <label className="flex cursor-pointer items-start gap-3">
      <input type="radio" name="retention" className="mt-1 size-4 shrink-0 accent-primary-600" checked={checked} onChange={onChange} />
      <span>
        <span className="block text-sm font-semibold text-slate-900">{title}</span>
        <span className="block text-sm leading-6 break-keep text-slate-600">{description}</span>
      </span>
    </label>
  )
}
