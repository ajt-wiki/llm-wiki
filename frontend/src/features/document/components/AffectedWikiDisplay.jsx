import { useState } from 'react'
import { Link } from 'react-router-dom'

export function AffectedWikiTitle({ wiki }) {
  if (wiki.deleted) {
    return (
      <span className="inline-flex min-w-0 items-center gap-1.5 text-slate-600">
        <span className="truncate">{wiki.title}</span>
        <span className="shrink-0 text-xs font-semibold text-rose-700">삭제됨</span>
      </span>
    )
  }
  return (
    <Link
      to={`/wiki/${wiki.wikiId}`}
      className="focus-ring min-w-0 truncate rounded-sm font-semibold text-primary-700 hover:underline"
    >
      {wiki.title}
    </Link>
  )
}

export function AffectedWikiContent({ wikis = [], expanded, onToggle }) {
  if (wikis.length === 0) {
    return <span className="text-slate-500">없음</span>
  }

  const first = wikis[0]
  const remainingCount = wikis.length - 1
  return (
    <div className="min-w-0">
      <div className="flex min-w-0 items-center gap-2">
        <AffectedWikiTitle wiki={first} />
        {remainingCount > 0 && (
          <button
            type="button"
            aria-expanded={expanded}
            onClick={onToggle}
            className="focus-ring shrink-0 rounded-sm text-xs text-slate-600 hover:text-slate-900 hover:underline"
          >
            외 {remainingCount}개
          </button>
        )}
      </div>

      {expanded && remainingCount > 0 && (
        <ul className="mt-1.5 space-y-1 text-left">
          {wikis.map((wiki) => (
            <li key={`${wiki.wikiId}-${wiki.deleted ? 'deleted' : 'live'}`} className="flex min-w-0 text-xs">
              <AffectedWikiTitle wiki={wiki} />
            </li>
          ))}
        </ul>
      )}
    </div>
  )
}

export default function AffectedWikiDisplay({ wikis }) {
  const [expanded, setExpanded] = useState(false)
  return (
    <AffectedWikiContent
      wikis={wikis}
      expanded={expanded}
      onToggle={() => setExpanded((open) => !open)}
    />
  )
}
