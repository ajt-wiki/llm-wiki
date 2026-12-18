import { Search } from 'lucide-react'
import { cn } from '@/shared/lib/cn'
import { useFollowingText } from './useFollowingText'

/** 목록 안에서 찾는 칸. Enter 로 찾고, 지우기(×)를 누르면 바로 전체 목록으로 돌아온다. */
export default function SearchField({ value = '', onSearch, label, className }) {
  const [text, setText] = useFollowingText(value)
  return (
    <form
      role="search"
      onSubmit={(event) => {
        event.preventDefault()
        onSearch(text.trim())
      }}
      className={cn(
        'flex h-9 min-w-0 flex-[1_1_10rem] items-center gap-2.5 rounded-lg border border-slate-300 bg-white px-3 focus-within:border-primary-600 focus-within:shadow-[0_0_0_3px_var(--color-primary-100)]',
        className,
      )}
    >
      <Search className="size-[18px] shrink-0 text-slate-500" />
      <input
        type="search"
        value={text}
        onChange={(event) => {
          setText(event.target.value)
          if (!event.target.value && value) onSearch('')
        }}
        aria-label={label}
        placeholder={label}
        className="min-w-0 flex-1 bg-transparent text-sm outline-none"
      />
    </form>
  )
}
