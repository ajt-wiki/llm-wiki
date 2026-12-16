import { useNavigate } from 'react-router-dom'
import { Search } from 'lucide-react'
import { searchPath } from '../searchTerms'

/** 상단바의 찾기 칸. 좁은 화면에서는 돋보기 단추만 두고 찾기 화면으로 보낸다. */
export default function TopSearch({ query }) {
  const navigate = useNavigate()

  function submit(event) {
    event.preventDefault()
    const text = new FormData(event.currentTarget).get('q')
    if (text.trim()) navigate(searchPath(text))
  }

  return (
    <>
      <button
        type="button"
        onClick={() => navigate('/search')}
        aria-label="회사 자료 찾기"
        className="focus-ring ml-auto flex size-9 shrink-0 items-center justify-center rounded-lg text-slate-600 hover:bg-slate-100 lg:hidden"
      >
        <Search className="size-5" />
      </button>
      <form
        // 다른 말로 다시 찾으면 칸의 글도 그 말로 바뀌어야 한다.
        key={query}
        role="search"
        onSubmit={submit}
        className="ml-auto hidden h-9 w-[330px] items-center gap-2.5 rounded-lg border border-slate-300 bg-white px-3 transition-shadow focus-within:border-primary-600 focus-within:shadow-[0_0_0_3px_var(--color-primary-100)] lg:flex"
      >
        <Search className="size-4 shrink-0 text-slate-500" />
        <input
          type="text"
          name="q"
          enterKeyHint="search"
          defaultValue={query}
          aria-label="회사 자료 찾기"
          placeholder="찾거나 물어보기"
          className="min-w-0 flex-1 bg-transparent text-sm text-slate-900 outline-none"
        />
      </form>
    </>
  )
}
