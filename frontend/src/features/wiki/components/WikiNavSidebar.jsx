import { useDeferredValue, useMemo, useState } from 'react'
import { Link } from 'react-router-dom'
import { FileText, Search } from 'lucide-react'
import { Select } from '@/components/ui'
import LoadError from '@/components/ui/LoadError'
import { SpaceTab } from '@/components/ui/SpaceName'
import { cn } from '@/shared/lib/cn'
import { loadErrorOf } from '@/shared/lib/loadError'
import { groupByCategory } from '../wikiGroups'
import { useWikiCategories, useWikis, useWikiSpaces } from '../queries'

// 위키 화면 왼쪽의 목록. 공간을 고르면 그 공간의 위키가 카테고리별로 펼쳐져 있다.
// 어느 공간을 보여 줄지는 화면(WikiPage)이 정한다 — 넓은 화면의 열과 좁은 화면의 서랍이 같은 공간을 보고,
// 빈 공간 안내도 같은 공간을 말해야 한다.
export default function WikiNavSidebar({ scopeKey, onScopeChange, selectedWikiId, onSelectWiki }) {
  const [keyword, setKeyword] = useState('')

  const { data: spaces = [] } = useWikiSpaces()
  const { data: categories = [] } = useWikiCategories(scopeKey)
  const filters = useMemo(() => ({ scopeKey, size: 100 }), [scopeKey])
  // 공간이 정해지기 전에 조회하면 전 범위 목록을 한 번 받아 트리가 깜빡인다.
  const listQuery = useWikis(filters, { enabled: Boolean(scopeKey) })
  const { data: wikiPage, isLoading } = listQuery
  const listError = loadErrorOf(listQuery)
  // 공간에 위키가 100개를 넘으면 받아 온 목록에 없는 위키가 있으므로 서버에서 찾는다.
  const overflow = (wikiPage?.totalCount ?? 0) > (wikiPage?.items?.length ?? 0)
  const term = useDeferredValue(keyword.trim())
  const { data: foundPage } = useWikis({ scopeKey, keyword: term, size: 100 }, { enabled: overflow && term.length > 0 })
  const groups = useMemo(() => {
    const all = (overflow && term ? foundPage?.items : wikiPage?.items) ?? []
    const named = term ? all.filter((wiki) => wiki.title.toLowerCase().includes(term.toLowerCase())) : all
    return groupByCategory(named, categories)
  }, [overflow, term, foundPage, wikiPage, categories])

  return (
    <nav aria-label="위키 목록" className="flex h-full min-h-0 w-full flex-col pt-[18px]">
      <div className="space-y-2.5 px-4">
        <div className="relative">
          <Select
            aria-label="공간 고르기"
            value={scopeKey}
            onChange={(event) => {
              onScopeChange(event.target.value)
              setKeyword('')
            }}
            className="h-9 pl-8 font-semibold"
          >
            {spaces.map((space) => (
              <option key={space.scopeKey} value={space.scopeKey}>
                {space.name}
              </option>
            ))}
          </Select>
          {scopeKey && <SpaceTab scopeKey={scopeKey} className="pointer-events-none absolute inset-y-0 left-3 my-auto" />}
        </div>
        <label className="flex h-9 items-center gap-2 rounded-lg border border-slate-300 bg-white px-3 focus-within:border-primary-600 focus-within:shadow-[0_0_0_3px_var(--color-primary-100)]">
          <Search className="size-4 shrink-0 text-slate-500" />
          <input
            type="text"
            value={keyword}
            onChange={(event) => setKeyword(event.target.value)}
            aria-label="위키 이름으로 찾기"
            placeholder="위키 이름으로 찾기"
            className="min-w-0 flex-1 bg-transparent text-sm outline-none"
          />
        </label>
      </div>

      <div className="thin-scroll mt-1.5 min-h-0 flex-1 overflow-y-auto px-4 pb-6">
        {isLoading ? (
          <div className="animate-pulse space-y-3 px-2 pt-4" aria-label="불러오는 중">
            {[80, 62, 70, 55, 74].map((width) => (
              <div key={width} className="h-4 rounded bg-slate-100" style={{ width: `${width}%` }} />
            ))}
          </div>
        ) : listError ? (
          <LoadError
            compact
            error={listError}
            onRetry={listQuery.refetch}
            title="위키 목록을 불러오지 못했습니다."
            className="px-2 pt-4"
          />
        ) : groups.length === 0 ? (
          <div className="px-2 pt-4 text-sm leading-6 text-slate-600">
            <p>{term ? '이 공간에는 이런 이름의 위키가 없습니다.' : '이 공간에는 아직 위키가 없습니다.'}</p>
            {term && (
              <Link
                to={`/search?q=${encodeURIComponent(term)}`}
                className="focus-ring mt-1.5 inline-block rounded-sm font-semibold text-primary-700 hover:underline"
              >
                모든 공간에서 찾기
              </Link>
            )}
          </div>
        ) : (
          groups.map((group) => (
            <section key={group.id}>
              {/* 누르는 줄에만 그림을 둔다. 왼쪽 메뉴에서 제목과 메뉴를 나누는 방식과 같다. */}
              <h2 className="flex items-center gap-2.5 px-2 pt-5 pb-1.5 text-xs text-slate-500 after:h-px after:flex-1 after:bg-slate-200">
                {group.name}
              </h2>
              <ul>
                {group.wikis.map((wiki) => (
                  <WikiItem
                    key={wiki.wikiId}
                    wiki={wiki}
                    active={String(wiki.wikiId) === String(selectedWikiId)}
                    onSelect={onSelectWiki}
                  />
                ))}
              </ul>
            </section>
          ))
        )}
      </div>
    </nav>
  )
}

function WikiItem({ wiki, active, onSelect }) {
  return (
    <li>
      <button
        type="button"
        aria-current={active ? 'page' : undefined}
        onClick={() => onSelect(wiki.wikiId)}
        className={cn(
          'focus-ring flex w-full items-center gap-2 rounded-lg px-2 py-1.5 text-left text-sm transition-colors',
          active ? 'bg-primary-100 font-bold text-slate-900' : 'font-medium text-slate-700 hover:bg-slate-100',
        )}
        // 다 보이는 이름까지 말풍선으로 띄우면 옆줄을 가린다. 잘린 이름만 띄운다.
        onMouseEnter={({ currentTarget }) => {
          const name = currentTarget.lastElementChild
          currentTarget.title = name.scrollWidth > name.clientWidth ? wiki.title : ''
        }}
      >
        <FileText className={cn('size-4 shrink-0', active ? 'text-primary-700' : 'text-slate-400')} />
        <span className="min-w-0 truncate">{wiki.title}</span>
      </button>
    </li>
  )
}
