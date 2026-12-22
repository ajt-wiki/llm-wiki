import { useCallback, useMemo, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import { ToastContext } from './ToastContext'
import ToastItem from './ToastItem'
import { addToast, durationOf } from './toastQueue'

// 앱 전역 토스트 공급자. main.jsx에서 AuthProvider 바깥 또는 안쪽에 감싼다.
export default function ToastProvider({ children }) {
  const [toasts, setToasts] = useState([])
  const idRef = useRef(0)

  const remove = useCallback((id) => {
    setToasts((prev) => prev.filter((t) => t.id !== id))
  }, [])

  // action: { label, onClick } — 알림 안에 누를 단추 하나(예: 「결과 보기」).
  const toast = useCallback(
    ({ tone = 'info', title, description, action, duration = durationOf(tone, { hasAction: Boolean(action) }) }) => {
      const id = ++idRef.current
      setToasts((prev) => addToast(prev, { id, tone, title, description, action }))
      if (duration > 0) {
        setTimeout(() => remove(id), duration)
      }
      return id
    },
    [remove],
  )

  const api = useMemo(() => {
    const fn = (opts) => toast(opts)
    fn.success = (title, description, options) => toast({ ...options, tone: 'success', title, description })
    fn.error = (title, description, options) => toast({ ...options, tone: 'error', title, description })
    fn.info = (title, description, options) => toast({ ...options, tone: 'info', title, description })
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
          {toasts.map((t) => (
            <ToastItem key={t.id} toast={t} onClose={() => remove(t.id)} />
          ))}
        </div>,
        document.body,
      )}
    </ToastContext.Provider>
  )
}
