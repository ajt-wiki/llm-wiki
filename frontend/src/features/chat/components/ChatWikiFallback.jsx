import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router-dom'
import { ArrowUpRight } from 'lucide-react'
import { qk } from '@/shared/api/queryKeys'
import { searchWikis } from '@/features/wiki/api'

const MAX_WIKIS = 3

// AI 답을 받지 못했을 때 위키 본문 검색(AI 없이 곧바로 된다)으로 답이 있을 만한 위키를 보여 준다.
// 서버는 그 사람이 읽을 수 있는 공간에서만 찾는다. 찾지 못했거나 검색마저 실패하면 아무것도 그리지 않는다 —
// 실패 안내 하나면 충분하고, 오류를 두 번 보일 까닭이 없다.
export default function ChatWikiFallback({ keyword, onNavigate }) {
  const { data } = useQuery({
    queryKey: [...qk.wikis.search(keyword), 'chat-fallback'],
    queryFn: () => searchWikis({ keyword, page: 1, size: MAX_WIKIS }),
    enabled: Boolean(keyword),
    retry: false,
    staleTime: 60 * 1000,
  })
  const wikis = (data?.items ?? []).slice(0, MAX_WIKIS)
  if (!wikis.length) return null

  return (
    <div className="mt-3 border-t border-slate-200 pt-2.5">
      <p className="text-xs font-semibold text-slate-700">이 위키에 답이 있을 수 있습니다</p>
      <ul className="mt-1.5 space-y-1.5">
        {wikis.map((wiki) => (
          <li key={wiki.wikiId}>
            <Link
              to={`/wiki/${wiki.wikiId}`}
              onClick={onNavigate}
              className="focus-ring flex items-center justify-between gap-2 rounded-lg border border-primary-100 bg-primary-50/60 px-3 py-2 transition hover:bg-primary-50"
            >
              <span className="min-w-0">
                <span className="block truncate text-xs font-semibold text-primary-700">{wiki.title}</span>
                {wiki.spaceName && <span className="text-xs text-slate-600">{wiki.spaceName} 공간</span>}
              </span>
              <ArrowUpRight className="size-3.5 shrink-0 text-slate-500" />
            </Link>
          </li>
        ))}
      </ul>
    </div>
  )
}
