import { CheckCircle2, AlertCircle, Info, X } from 'lucide-react'
import { cn } from '@/shared/lib/cn'

const TONE_STYLES = {
  success: { icon: CheckCircle2, iconColor: 'text-emerald-600' },
  error: { icon: AlertCircle, iconColor: 'text-rose-600' },
  info: { icon: Info, iconColor: 'text-primary-600' },
}

/**
 * 알림 한 개. action({ label, onClick })을 주면 「결과 보기」처럼 누를 단추를 하나 단다.
 * 단추를 누르면 할 일을 하고 알림을 닫는다.
 */
export default function ToastItem({ toast, onClose }) {
  const style = TONE_STYLES[toast.tone] ?? TONE_STYLES.info
  const Icon = style.icon
  return (
    <div
      role={toast.tone === 'error' ? 'alert' : 'status'}
      className="pointer-events-auto flex w-max max-w-full items-start gap-2.5 rounded-xl border border-slate-300 bg-white py-3 pr-2.5 pl-4 shadow-lg sm:max-w-md"
    >
      <Icon className={cn('mt-0.5 size-[18px] shrink-0', style.iconColor)} />
      <div className="min-w-0 flex-1 text-sm leading-6 break-keep">
        {toast.title && <p className="font-semibold text-slate-900">{toast.title}</p>}
        {toast.description && <p className="text-slate-600">{toast.description}</p>}
      </div>
      {toast.action && (
        <button
          type="button"
          onClick={() => {
            toast.action.onClick()
            onClose()
          }}
          className="focus-ring shrink-0 rounded px-2 py-0.5 text-sm leading-6 font-semibold text-primary-700 hover:bg-primary-50 hover:underline"
        >
          {toast.action.label}
        </button>
      )}
      <button
        type="button"
        onClick={onClose}
        className="focus-ring grid size-6 shrink-0 place-items-center rounded text-slate-500 hover:bg-slate-100 hover:text-slate-900"
        aria-label="알림 닫기"
      >
        <X className="size-4" />
      </button>
    </div>
  )
}
