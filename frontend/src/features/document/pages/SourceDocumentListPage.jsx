import { useMemo } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { Search, Upload } from 'lucide-react'
import { EmptyState, Pagination, Select } from '@/components/ui'
import { SpaceTab } from '@/components/ui/SpaceName'
import { useSpaces } from '@/features/space/queries'
import { cn } from '@/shared/lib/cn'
import DocumentSectionTabs from '../components/DocumentSectionTabs'
import SourceDocumentTable from '../components/SourceDocumentTable'
import { useDocuments } from '../queries'
import { SOURCE_DOCUMENTS } from '../sourceDocuments'
import { sourceFacets } from '../sourceFacets'

const PAGE_SIZE = 20
const FACET_SIZE = 100
const FILTER_KEYS = ['scopeKey', 'categoryId', 'keyword']
const SORTS = [
  { value: 'updatedAt,desc', label: '최근 바뀐 순' },
  { value: 'updatedAt,asc', label: '오래된 순' },
  { value: 'originalFileName,asc', label: '이름 순' },
]
const NO_ITEMS = []

// 원본 문서 목록. 어떤 파일이 어느 공간에 있고 어떤 위키가 되었는지 찾아보는 화면이다.
export default function SourceDocumentListPage() {
  const [searchParams, setSearchParams] = useSearchParams()
  const filters = Object.fromEntries(
    FILTER_KEYS.map((key) => [key, searchParams.get(key)]).filter(([, value]) => value),
  )
  const sort = SORTS.some((option) => option.value === searchParams.get('sort'))
    ? searchParams.get('sort')
    : SORTS[0].value
  const page = Number(searchParams.get('page') ?? '1')

  const { data, isLoading } = useDocuments({ ...filters, ...SOURCE_DOCUMENTS, sort, page, size: PAGE_SIZE })
  const { data: allData } = useDocuments({ ...SOURCE_DOCUMENTS, page: 1, size: FACET_SIZE })
  const { data: spaces = NO_ITEMS } = useSpaces()

  const all = allData?.items ?? NO_ITEMS
  const partial = (allData?.totalCount ?? 0) > all.length
  const facets = useMemo(
    () => sourceFacets({ documents: all, spaces, scopeKey: filters.scopeKey, partial }),
    [all, spaces, filters.scopeKey, partial],
  )

  // 조건을 바꾸면 첫 쪽부터 다시 본다.
  function update(patch) {
    const params = new URLSearchParams(searchParams)
    for (const [key, value] of Object.entries({ ...patch, page: null })) {
      if (value) params.set(key, value)
      else params.delete(key)
    }
    setSearchParams(params)
  }

  function goToPage(next) {
    const params = new URLSearchParams(searchParams)
    params.set('page', String(next))
    setSearchParams(params)
  }

  const spaceItems = [{ id: '', name: '모든 공간', count: allData?.totalCount ?? null }, ...facets.spaces]
  const selectSpace = (scopeKey) => update({ scopeKey, categoryId: null })
  const selectCategory = (categoryId) => update({ categoryId: categoryId === filters.categoryId ? null : categoryId })

  return (
    <section>
      <DocumentSectionTabs />

      <div className="grid gap-6 pt-5 xl:grid-cols-[160px_minmax(0,1fr)]">
        <aside className="hidden xl:block" aria-label="공간과 카테고리">
          <FacetList title="공간" items={spaceItems} selected={filters.scopeKey ?? ''} onSelect={selectSpace} withTab />
          {facets.categories.length > 0 && (
            <FacetList
              title="카테고리"
              items={facets.categories}
              selected={filters.categoryId}
              onSelect={selectCategory}
              className="mt-4"
            />
          )}
        </aside>

        <div className="min-w-0">
          <div className="mb-3 flex flex-wrap items-center gap-2.5">
            <FileNameSearch
              key={filters.keyword ?? ''}
              value={filters.keyword ?? ''}
              onSearch={(keyword) => update({ keyword })}
            />
            <FacetSelect
              label="공간 고르기"
              items={spaceItems}
              selected={filters.scopeKey}
              onSelect={selectSpace}
            />
            <FacetSelect
              label="카테고리 고르기"
              items={[{ id: '', name: '모든 카테고리' }, ...facets.categories]}
              selected={filters.categoryId}
              onSelect={(categoryId) => update({ categoryId })}
            />
            <div className="w-36 shrink-0">
              <Select
                aria-label="정렬"
                value={sort}
                onChange={(event) => update({ sort: event.target.value })}
                options={SORTS}
                className="h-9"
              />
            </div>
            <Link
              to="/admin/documents"
              className="focus-ring inline-flex h-9 shrink-0 items-center gap-2 rounded-lg bg-primary-600 px-4 text-sm font-semibold text-white hover:bg-primary-700"
            >
              <Upload className="size-4" />
              자료 올리기
            </Link>
          </div>

          <SourceDocumentTable
            documents={data?.items ?? NO_ITEMS}
            loading={isLoading}
            emptyState={
              Object.keys(filters).length > 0 ? (
                <EmptyState title="조건에 맞는 문서가 없습니다" description="공간이나 카테고리, 파일 이름을 바꿔 보세요." />
              ) : (
                <EmptyState title="아직 문서가 없습니다" description="「자료 올리기」로 올린 문서가 여기에 모입니다." />
              )
            }
          />
          <Pagination page={page} totalPages={data?.totalPages ?? 0} onChange={goToPage} className="py-4" />
        </div>
      </div>
    </section>
  )
}

function FacetList({ title, items, selected, onSelect, withTab = false, className }) {
  return (
    <div className={className}>
      <h2 className="px-2 pb-1.5 text-xs font-semibold text-slate-500">{title}</h2>
      <ul className="space-y-px">
        {items.map((item) => {
          const active = item.id === selected
          return (
            <li key={item.id}>
              <button
                type="button"
                aria-pressed={active}
                onClick={() => onSelect(item.id)}
                className={cn(
                  'focus-ring flex h-8 w-full items-center gap-2 rounded-lg px-2 text-left text-sm transition-colors',
                  active ? 'bg-primary-100 font-bold text-slate-900' : 'font-medium text-slate-700 hover:bg-slate-100',
                )}
              >
                {withTab && item.id && <SpaceTab scopeKey={item.id} />}
                <span className="min-w-0 flex-1 truncate" title={item.name}>
                  {item.name}
                </span>
                {item.count != null && <span className="font-medium text-slate-600 tabular-nums">{item.count}</span>}
              </button>
            </li>
          )
        })}
      </ul>
    </div>
  )
}

// 왼쪽 목록이 들어갈 자리가 없는 폭에서 대신 쓴다.
function FacetSelect({ label, items, selected, onSelect }) {
  return (
    <div className="min-w-32 flex-1 sm:max-w-40 xl:hidden">
      <Select
        aria-label={label}
        value={selected ?? ''}
        onChange={(event) => onSelect(event.target.value)}
        options={items.map((item) => ({ value: item.id, label: item.name }))}
        className="h-9"
      />
    </div>
  )
}

function FileNameSearch({ value, onSearch }) {
  return (
    <form
      role="search"
      onSubmit={(event) => {
        event.preventDefault()
        onSearch(new FormData(event.currentTarget).get('keyword').trim())
      }}
      className="flex h-9 min-w-0 flex-[1_1_10rem] items-center gap-2.5 rounded-lg border border-slate-300 bg-white px-3 focus-within:border-primary-600 focus-within:shadow-[0_0_0_3px_var(--color-primary-100)]"
    >
      <Search className="size-[18px] shrink-0 text-slate-500" />
      <input
        name="keyword"
        type="search"
        defaultValue={value}
        // 지우기(×)를 누르면 바로 전체 목록으로 돌아온다.
        onChange={(event) => {
          if (!event.target.value && value) onSearch('')
        }}
        aria-label="파일 이름으로 찾기"
        placeholder="파일 이름으로 찾기"
        className="min-w-0 flex-1 bg-transparent text-sm outline-none"
      />
    </form>
  )
}
