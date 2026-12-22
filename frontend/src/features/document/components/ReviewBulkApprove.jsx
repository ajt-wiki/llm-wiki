import { Button } from '@/components/ui'
import { bulkResultText } from '../bulkApprove'

const SHOWN_NAMES = 5

// 자료 승인 목록 위의 줄. 보이는 자료를 모두 고르거나 풀고, 고른 것이 있을 때만 승인 단추를 보인다.
export function BulkApproveBar({ count, checkedCount, pending = false, onToggleAll, onApprove }) {
  const allChecked = count > 0 && checkedCount === count
  return (
    <div className="flex min-h-8 items-center justify-between gap-2 px-3 pb-2">
      <label className="flex cursor-pointer items-center gap-2 text-sm font-medium text-slate-700">
        <input
          type="checkbox"
          className="size-4 shrink-0 accent-primary-600"
          checked={allChecked}
          disabled={pending}
          onChange={onToggleAll}
        />
        모두 선택
      </label>
      {checkedCount > 0 && (
        <Button size="sm" loading={pending} disabled={pending} onClick={onApprove}>
          선택한 {checkedCount}개 승인
        </Button>
      )}
    </div>
  )
}

// 확인 창에 적을 자료 이름. 많으면 앞의 몇 개만 적는다.
export function BulkApproveNames({ documents }) {
  const shown = documents.slice(0, SHOWN_NAMES)
  const rest = documents.length - shown.length
  return (
    <ul className="space-y-0.5 text-sm text-slate-700">
      {shown.map((document) => (
        <li key={document.documentId} className="truncate" title={document.originalFileName}>
          {document.originalFileName}
        </li>
      ))}
      {rest > 0 && <li className="text-slate-500">외 {rest}개</li>}
    </ul>
  )
}

const HELD_MESSAGE = '비슷한 자료가 있어 하나씩 승인해야 합니다'

// 한꺼번에 승인하고 남은 자료. 실패한 자료와 비슷한 자료가 있어 남긴 자료를 적는다.
// 이름을 누르면 오른쪽에 열어 볼 수 있고, 실패한 자료는 다시 시도할 수 있다.
export function BulkApproveFailures({ result, pending = false, onRetry, onOpen, onDismiss }) {
  const held = result.held ?? []
  const failed = result.failed.length > 0
  const rows = [
    ...result.failed,
    ...held.map((document) => ({ document, message: HELD_MESSAGE })),
  ]
  return (
    <div
      role={failed ? 'alert' : 'status'}
      className={
        failed
          ? 'mx-3 mb-3 rounded-lg border border-rose-200 bg-rose-50 px-3 py-2.5'
          : 'mx-3 mb-3 rounded-lg border border-primary-200 bg-primary-50 px-3 py-2.5'
      }
    >
      <p className={failed ? 'text-sm font-bold text-rose-800' : 'text-sm font-bold text-slate-900'}>
        {bulkResultText(result)}
      </p>
      <ul className="mt-1 space-y-1 text-xs leading-5 text-slate-700">
        {rows.map(({ document, message }) => (
          <li key={document.documentId} className="break-keep">
            <button
              type="button"
              className="focus-ring rounded-sm font-semibold text-primary-700 hover:underline"
              onClick={() => onOpen(document.documentId)}
            >
              {document.originalFileName}
            </button>{' '}
            — {message}
          </li>
        ))}
      </ul>
      <div className="mt-2 flex gap-2">
        {failed && (
          <Button size="sm" variant="outline" loading={pending} disabled={pending} onClick={onRetry}>
            다시 시도
          </Button>
        )}
        <Button size="sm" variant="ghost" disabled={pending} onClick={onDismiss}>
          닫기
        </Button>
      </div>
    </div>
  )
}
