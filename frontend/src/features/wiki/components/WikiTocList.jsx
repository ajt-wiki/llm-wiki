// 목차 목록. 제목 아래 줄(WikiArticleBar)의 「목차」를 누르면 나온다.

// 목차 클릭 → 본문의 같은 id 헤딩으로 스크롤. 본문이 별도 스크롤 컨테이너일 수도 있어
// DOM id 로 찾아 scrollIntoView 한다. 헤딩이 sticky 바 뒤로 숨지 않게 하는 상단 여백은
// 본문 헤딩의 scroll-margin-top(= `--wiki-anchor-offset`, WikiArticleBar 가 실측해 넣는다)이 맡는다.
function scrollToHeading(id) {
  document.getElementById(id)?.scrollIntoView({ behavior: 'smooth', block: 'start' })
}

/** `onNavigate` 는 목차를 담은 팝오버·서랍이 스스로 닫히기 위한 것이다(선택). */
export default function WikiTocList({ headings, onNavigate }) {
  if (!headings?.length) return <p className="text-xs text-slate-400">표시할 목차가 없습니다.</p>

  const top = Math.min(...headings.map((heading) => heading.level))

  return (
    <ol className="space-y-0.5">
      {headings.map((heading, index) => (
        <li
          key={`${heading.id}-${index}`}
          style={{ marginLeft: `${(heading.level - top) * 12}px` }}
        >
          <button
            type="button"
            onClick={() => {
              scrollToHeading(heading.id)
              onNavigate?.()
            }}
            className={`focus-ring block w-full rounded-lg px-2.5 py-1.5 text-left text-sm transition-colors hover:bg-primary-50 hover:text-primary-700 ${
              heading.level === top ? 'font-semibold text-slate-900' : 'text-slate-600'
            }`}
          >
            {heading.label}
          </button>
        </li>
      ))}
    </ol>
  )
}
