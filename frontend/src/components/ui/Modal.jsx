import { useId } from 'react'
import { createPortal } from 'react-dom'
import { X } from 'lucide-react'
import { cn } from '@/shared/lib/cn'
import { useDialog } from './useDialog'

const SIZES = {
  sm: 'max-w-sm',
  md: 'max-w-md',
  lg: 'max-w-lg',
  xl: 'max-w-2xl',
  // 화면을 거의 다 쓰는 크기. 원본 문서를 크게 펼쳐 보는 용도다.
  full: 'max-w-[100rem]',
}

/**
 * 화면 가운데에 뜨는 창. Esc 나 바깥을 눌러 닫는다. 초점과 키보드는 useDialog 가 맡는다.
 * onSubmit 을 주면 창 전체가 폼이 되어 글자 칸에서 Enter 로 저장한다(저장 단추는 type="submit").
 */
export default function Modal({
  open,
  onClose,
  onSubmit,
  title,
  description,
  size = 'md',
  footer,
  footerClassName,
  closeOnOverlay = true,
  showClose = true,
  children,
}) {
  const id = useId()
  const panelRef = useDialog({ open, onClose })

  if (!open) return null

  const Panel = onSubmit ? 'form' : 'div'
  return createPortal(
    <div className="fixed inset-0 z-50 flex items-center justify-center p-4">
      <div
        className="absolute inset-0 bg-slate-900/40 backdrop-blur-sm"
        onClick={closeOnOverlay ? onClose : undefined}
        aria-hidden="true"
      />
      <Panel
        ref={panelRef}
        role="dialog"
        aria-modal="true"
        aria-labelledby={title ? `${id}-title` : undefined}
        aria-describedby={description ? `${id}-description` : undefined}
        tabIndex={-1}
        {...(onSubmit && {
          noValidate: true,
          onSubmit: (event) => {
            event.preventDefault()
            // 이 창을 띄운 화면도 폼이면 그 폼까지 함께 보내지 않게 한다.
            event.stopPropagation()
            onSubmit()
          },
        })}
        className={cn(
          'relative z-10 flex max-h-[calc(100dvh-2rem)] w-full flex-col overflow-hidden rounded-xl bg-white shadow-xl outline-none',
          SIZES[size],
        )}
      >
        {(title || (onClose && showClose)) && (
          <div className="flex shrink-0 items-start justify-between gap-4 px-6 pt-5">
            <div className="min-w-0">
              {title && (
                <h2 id={`${id}-title`} className="text-lg font-bold break-words text-slate-900">
                  {title}
                </h2>
              )}
              {description && (
                <p id={`${id}-description`} className="mt-1 text-sm leading-6 break-keep text-slate-600">
                  {description}
                </p>
              )}
            </div>
            {onClose && showClose && (
              <button
                type="button"
                onClick={onClose}
                className="focus-ring -mr-2 rounded-lg p-1.5 text-slate-500 hover:bg-slate-100 hover:text-slate-900"
                aria-label="닫기"
              >
                <X className="size-5" />
              </button>
            )}
          </div>
        )}
        <div className="min-h-0 flex-1 overflow-y-auto px-6 py-4">{children}</div>
        {footer && (
          <div className={cn('flex shrink-0 items-center justify-end gap-2 border-t border-slate-200 px-6 py-4', footerClassName)}>
            {footer}
          </div>
        )}
      </Panel>
    </div>,
    document.body,
  )
}
