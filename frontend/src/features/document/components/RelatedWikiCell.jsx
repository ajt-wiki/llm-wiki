import { Link } from 'react-router-dom'

/** 이 자료로 만든 위키. 첫 위키만 이름을 적고 나머지는 수로 적는다. */
export default function RelatedWikiCell({ wikis }) {
  if (!wikis?.length) return <span className="text-slate-500">없음</span>
  const [first, ...rest] = wikis
  return (
    <span className="flex items-center gap-1.5" title={wikis.map((wiki) => wiki.title).join(', ')}>
      <Link
        to={`/wiki/${first.wikiId}`}
        className="focus-ring max-w-40 truncate rounded-sm font-semibold text-primary-700 hover:underline"
      >
        {first.title}
      </Link>
      {rest.length > 0 && <span className="text-xs text-slate-500">외 {rest.length}개</span>}
    </span>
  )
}
