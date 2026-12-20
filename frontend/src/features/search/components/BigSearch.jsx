import { useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { ArrowRight, Layers } from 'lucide-react'
import { searchPath } from '../searchTerms'

/** 홈 한가운데의 찾기 칸. 위키 본문과 원본 문서를 곧바로 찾고, 문장이면 결과 화면에서 AI에게 물어볼 수 있다. */
export default function BigSearch({ autoFocus = false }) {
  const navigate = useNavigate()
  const [text, setText] = useState('')

  function submit(event) {
    event.preventDefault()
    if (text.trim()) navigate(searchPath(text))
  }

  return (
    <form
      role="search"
      onSubmit={submit}
      className="rounded-[14px] border border-slate-300 bg-white pt-4 pr-3.5 pb-3 pl-5 shadow-[0_2px_10px_rgba(20,24,34,0.06)] transition-shadow focus-within:border-primary-600 focus-within:shadow-[0_0_0_3px_var(--color-primary-100)]"
    >
      <input
        type="text"
        enterKeyHint="search"
        value={text}
        onChange={(event) => setText(event.target.value)}
        autoFocus={autoFocus}
        aria-label="회사 자료 찾기"
        placeholder="예: 연차는 며칠 전에 신청해야 하나요?"
        className="w-full bg-transparent pt-1 pb-4 text-lg text-slate-900 outline-none"
      />
      <div className="flex items-center gap-2 text-sm text-slate-500">
        <Layers className="size-4 shrink-0" />
        <span className="min-w-0">볼 수 있는 모든 공간에서 찾습니다</span>
        <button
          type="submit"
          aria-label="찾기"
          className="focus-ring ml-auto flex size-[38px] shrink-0 items-center justify-center rounded-[10px] bg-primary-600 text-white transition-colors hover:bg-primary-700"
        >
          <ArrowRight className="size-5" />
        </button>
      </div>
    </form>
  )
}
