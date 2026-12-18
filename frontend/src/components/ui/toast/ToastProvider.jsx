import { useCallback, useMemo, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import { CheckCircle2, AlertCircle, Info, X } from 'lucide-react'
import { cn } from '@/shared/lib/cn'
import { ToastContext } from './ToastContext'
import { addToast, durationOf } from './toastQueue'

const TONE_STYLES = {
  success: { icon: CheckCircle2, iconColor: 'text-emerald-600' },
  error: { icon: AlertCircle, iconColor: 'text-rose-600' },
  info: { icon: Info, iconColor: 'text-primary-600' },
}

// 앱 전역 토스트 공급자. main.jsx에서 AuthProvider 바깥 또는 안쪽에 감싼다.
export default function ToastProvider({ children }) {
  const [toasts, setToasts] = useState([])
  const idRef = useRef(0)

  const remove = useCallback((id) => {
    setToasts((prev) => prev.filter((t) => t.id !== id))
  }, [])

  const toast = useCallback(
    ({ tone = 'info', title, description, duration = durationOf(tone) }) => {
      const id = ++idRef.current
      setToasts((prev) => addToast(prev, { id, tone, title, description }))
      if (duration > 0) {
        setTimeout(() => remove(id), duration)
      }
      return id
    },
    [remove],
  )

  const api = useMemo(() => {
    const fn = (opts) => toast(opts)
    fn.success = (title, description) => toast({ tone: 'success', title, description })
    fn.error = (title, description) => toast({ tone: 'error', title, description })
    fn.info = (title, description) => toast({ tone: 'info', title, description })
    fn.remove = remove
    return fn
  }, [toast, remove])

  return (
    <ToastContext.Provider value={api}>
      {children}
      {createPortal(
        // 위쪽에는 찾기 칸과 단추가 있어 아래 가운데에 띄운다. 창이 떠 있을 때는 창의 저장 단추가
        // 아래에 있으므로 위로 옮긴다.
        <div className="pointer-events-none fixed inset-x-4 bottom-6 z-[100] flex flex-col items-center gap-2 [body:has([role=dialog]:not([inert]))_&]:top-4 [body:has([role=dialog]:not([inert]))_&]:bottom-auto">
          {toasts.map((t) => {
            const style = TONE_STYLES[t.tone] ?? TONE_STYLES.info
            const Icon = style.icon
            return (
              <div
                key={t.id}
                role={t.tone === 'error' ? 'alert' : 'status'}
                className="pointer-events-auto flex w-max max-w-full items-start gap-2.5 rounded-xl border border-slate-300 bg-white py-3 pr-2.5 pl-4 shadow-lg sm:max-w-md"
              >
                <Icon className={cn('mt-0.5 size-[18px] shrink-0', style.iconColor)} />
                <div className="min-w-0 flex-1 text-sm leading-6 break-keep">
                  {t.title && <p className="font-semibold text-slate-900">{t.title}</p>}
                  {t.description && <p className="text-slate-600">{t.description}</p>}
                </div>
                <button
                  type="button"
                  onClick={() => remove(t.id)}
                  className="focus-ring grid size-6 shrink-0 place-items-center rounded text-slate-500 hover:bg-slate-100 hover:text-slate-900"
                  aria-label="알림 닫기"
                >
                  <X className="size-4" />
                </button>
              </div>
            )
          })}
        </div>,
        document.body,
      )}
    </ToastContext.Provider>
  )
}
