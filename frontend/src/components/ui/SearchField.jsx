import { Search } from 'lucide-react'
import { cn } from '@/shared/lib/cn'

/** 목록 안에서 찾는 칸. Enter 로 찾고, 지우기(×)를 누르면 바로 전체 목록으로 돌아온다. */
export default function SearchField({ value = '', onSearch, label, className }) {
  return (
    <form
      // 주소나 단추로 조건이 바뀌면 칸의 글도 따라 바뀌어야 한다.
      key={value}
      role="search"
      onSubmit={(event) => {
        event.preventDefault()
        onSearch(new FormData(event.currentTarget).get('keyword').trim())
      }}
      className={cn(
        'flex h-9 min-w-0 flex-[1_1_10rem] items-center gap-2.5 rounded-lg border border-slate-300 bg-white px-3 focus-within:border-primary-600 focus-within:shadow-[0_0_0_3px_var(--color-primary-100)]',
        className,
      )}
    >
      <Search className="size-[18px] shrink-0 text-slate-500" />
      <input
        name="keyword"
        type="search"
        defaultValue={value}
        onChange={(event) => {
          if (!event.target.value && value) onSearch('')
        }}
        aria-label={label}
        placeholder={label}
        className="min-w-0 flex-1 bg-transparent text-sm outline-none"
      />
    </form>
  )
}
