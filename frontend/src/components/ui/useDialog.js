import { useEffect, useRef } from 'react'
import { createDialogStack, nextFocusIndex } from './dialogStack'

const dialogs = createDialogStack()

const FOCUSABLE =
  'a[href], button:not([disabled]), input:not([disabled]):not([type="hidden"]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])'
const TEXT_FIELD =
  'textarea:not([disabled]), input:not([disabled]):not([readonly]):not([type="hidden"]):not([type="checkbox"]):not([type="radio"]):not([type="file"])'

const visible = (element) => element.getClientRects().length > 0

/**
 * 창(대화상자, 서랍)이 열려 있는 동안의 초점과 키보드. 돌려주는 ref 를 창의 바깥 요소에 단다.
 *   - 열리면 첫 글자 칸, 없으면 창 자체로 초점을 옮기고 닫히면 열었던 단추로 돌려준다.
 *   - Tab 은 창 안에서만 돈다. Esc 는 맨 위의 창만 닫는다(onClose 가 없으면 닫지 않는다).
 */
export function useDialog({ open, onClose }) {
  const panelRef = useRef(null)
  const closeRef = useRef(onClose)
  useEffect(() => {
    closeRef.current = onClose
  })

  useEffect(() => {
    if (!open) return
    const id = {}
    const leave = dialogs.open(id)
    const opener = document.activeElement
    const panel = panelRef.current
    // 손으로 만지는 화면에서 글자 칸에 초점을 주면 자판이 올라와 창을 가린다.
    const touch = window.matchMedia('(pointer: coarse)').matches
    const firstField = touch ? null : [...panel.querySelectorAll(TEXT_FIELD)].find(visible)
    ;(firstField ?? panel).focus({ preventScroll: true })
    document.body.style.overflow = 'hidden'

    const onKey = (event) => {
      if (event.defaultPrevented || !dialogs.isTop(id)) return
      // 한글을 조합하는 중의 Esc 는 조합을 끝내는 키다.
      if (event.key === 'Escape' && !event.isComposing) {
        event.preventDefault()
        closeRef.current?.()
      }
      if (event.key === 'Tab') {
        const items = [...panel.querySelectorAll(FOCUSABLE)].filter(visible)
        if (!items.length) {
          event.preventDefault()
          return
        }
        const next = nextFocusIndex({
          index: items.indexOf(document.activeElement),
          count: items.length,
          backward: event.shiftKey,
        })
        if (next === null) return
        event.preventDefault()
        items[next].focus()
      }
    }
    document.addEventListener('keydown', onKey)
    return () => {
      document.removeEventListener('keydown', onKey)
      leave()
      if (dialogs.isEmpty()) document.body.style.overflow = ''
      if (opener?.isConnected) opener.focus({ preventScroll: true })
    }
  }, [open])

  return panelRef
}
