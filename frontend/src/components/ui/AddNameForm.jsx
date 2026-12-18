import { useRef, useState } from 'react'
import { Plus } from 'lucide-react'
import { sanitizePlainName } from '@/shared/lib/sanitizePlainName'
import Button from './Button'

/**
 * 목록 위에서 이름 하나를 적어 바로 추가하는 줄. 이름에 쓸 수 없는 기호는 지운다(sanitizePlainName).
 * onAdd(name, reset) — 추가에 성공하면 reset 을 불러 칸을 비운다. children 은 이름 앞에 놓을 고르는 칸.
 * blockedReason — 아직 추가할 수 없는 까닭. 이름을 적기 시작하면 보여 준다.
 */
export default function AddNameForm({ label, maxLength, pending, blockedReason = '', onAdd, children }) {
  const [name, setName] = useState('')
  const composingRef = useRef(false)
  const inputRef = useRef(null)

  return (
    <form
      className="flex min-w-0 flex-[1_1_20rem] flex-wrap items-start gap-2.5"
      onSubmit={(event) => {
        event.preventDefault()
        if (name.trim() && !blockedReason && !pending) onAdd(name.trim(), () => setName(''))
      }}
    >
      {children}
      <div className="min-w-40 flex-1">
        <input
          ref={inputRef}
          value={name}
          maxLength={maxLength}
          aria-label={label}
          placeholder={label}
          aria-invalid={name.length >= maxLength}
          // 한글을 조합하는 동안 글자를 걸러 내면 조합이 끊긴다. 다 적은 뒤에 거른다.
          onCompositionStart={() => {
            composingRef.current = true
          }}
          onCompositionEnd={() => {
            requestAnimationFrame(() => {
              composingRef.current = false
              setName(sanitizePlainName(inputRef.current?.value ?? ''))
            })
          }}
          onChange={(event) => {
            const { value } = event.target
            setName(composingRef.current ? value : sanitizePlainName(value))
          }}
          className="h-9 w-full rounded-lg border border-slate-300 bg-white px-3 text-sm outline-none focus:border-primary-600 focus:shadow-[0_0_0_3px_var(--color-primary-100)]"
        />
        {name.length >= maxLength && (
          <p className="mt-1 text-xs text-rose-600">이름은 최대 {maxLength}자까지 적을 수 있습니다.</p>
        )}
        {blockedReason && name.trim() && <p className="mt-1 text-xs text-slate-600">{blockedReason}</p>}
      </div>
      <Button type="submit" className="h-9 font-semibold" loading={pending} disabled={Boolean(blockedReason) || !name.trim()}>
        {!pending && <Plus className="size-4" />} 추가
      </Button>
    </form>
  )
}
