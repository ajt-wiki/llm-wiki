import { useState } from 'react'
import { Link } from 'react-router-dom'
import { RotateCw } from 'lucide-react'
import { cn } from '@/shared/lib/cn'
import { listAddress } from '@/shared/lib/listAddress'
import { isMissing } from '@/shared/lib/loadError'
import Button from './Button'

const LINK = 'focus-ring rounded-sm font-semibold text-primary-700 underline-offset-2 hover:underline'

/**
 * 불러오지 못했을 때 보여 주는 한 문장과 「다시 시도」. 비어 있다는 안내(EmptyState)와 나눈다 —
 * 불러오지 못했는데 「없습니다」라고 하면 사람은 정말 없는 줄 안다.
 *
 * missingTitle 을 주면 없거나 볼 수 없는 것(403·404)에는 그 문장만 내고 다시 시도는 두지 않는다. 다시 해도 같다.
 * backTo 를 주면 목록으로 돌아가는 링크를 함께 둔다. compact 는 좁은 자리(옆 목록, 고르는 칸 아래)에 한 줄로 낸다.
 */
export default function LoadError({
  error,
  onRetry,
  title = '목록을 불러오지 못했습니다.',
  missingTitle,
  backTo,
  backLabel = '목록으로',
  compact = false,
  className,
}) {
  const [retrying, setRetrying] = useState(false)
  const missing = Boolean(missingTitle) && isMissing(error)
  const canRetry = Boolean(onRetry) && !missing

  async function retry() {
    setRetrying(true)
    try {
      await onRetry()
    } finally {
      setRetrying(false)
    }
  }

  const back = backTo && (
    <Link to={listAddress(backTo)} className={LINK}>
      {backLabel}
    </Link>
  )

  if (compact) {
    return (
      <span role="alert" className={cn('block text-sm leading-6 text-slate-700', className)}>
        {missing ? missingTitle : title}
        {canRetry && (
          <>
            {' '}
            <button type="button" onClick={retry} disabled={retrying} className={cn(LINK, 'disabled:opacity-50')}>
              다시 시도
            </button>
          </>
        )}
        {back && <> {back}</>}
      </span>
    )
  }

  return (
    <div role="alert" className={cn('flex flex-col items-center gap-3 px-6 py-12 text-center', className)}>
      <p className="text-[0.9375rem] font-semibold text-slate-900">{missing ? missingTitle : title}</p>
      {(canRetry || back) && (
        <div className="flex flex-wrap items-center justify-center gap-x-4 gap-y-2 text-sm">
          {canRetry && (
            <Button variant="outline" size="sm" loading={retrying} onClick={retry}>
              {!retrying && <RotateCw className="size-4" />} 다시 시도
            </Button>
          )}
          {back}
        </div>
      )}
    </div>
  )
}
