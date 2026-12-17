import { cn } from '@/shared/lib/cn'

/**
 * 왼쪽 목록에서 고르고 오른쪽에서 내용을 보는 화면. 두 칸은 선으로만 나누고 화면 끝까지 쓴다
 * (음수 여백은 AppShell 의 여백만큼). 위에 탭 줄이 있으면 belowBar 를 준다.
 */
export default function SplitView({ list, belowBar = false, children }) {
  const height = belowBar ? 'lg:min-h-[calc(100vh-105px)]' : 'lg:min-h-[calc(100vh-60px)]'
  const listHeight = belowBar ? 'lg:h-[calc(100vh-105px)]' : 'lg:h-[calc(100vh-60px)]'
  return (
    <div
      data-fill
      className={cn(
        '-mt-6 -mr-4 -mb-12 -ml-6 grid grid-cols-[minmax(0,1fr)] items-start lg:grid-cols-[18rem_minmax(0,1fr)]',
        height,
      )}
    >
      <aside
        className={cn(
          'border-b border-slate-200 px-3 py-4 lg:sticky lg:top-0 lg:overflow-y-auto lg:border-r lg:border-b-0',
          listHeight,
        )}
      >
        {list}
      </aside>
      <div className="min-w-0 lg:self-stretch">{children}</div>
    </div>
  )
}

/** 왼쪽 목록의 한 줄. 좁은 화면에서는 목록이 길어지지 않게 안에서 민다. */
export function SplitList({ items, selectedKey, onSelect, itemKey, render }) {
  return (
    <ul className="max-h-48 space-y-px overflow-y-auto lg:max-h-none lg:overflow-visible">
      {items.map((item) => {
        const active = item[itemKey] === selectedKey
        const { title, detail } = render(item)
        return (
          <li key={item[itemKey]}>
            <button
              type="button"
              aria-current={active}
              onClick={() => onSelect(item[itemKey])}
              className={cn(
                'focus-ring w-full rounded-lg px-3 py-2 text-left transition-colors',
                active ? 'bg-primary-100' : 'hover:bg-slate-100',
              )}
            >
              <p className={cn('truncate text-sm text-slate-900', active ? 'font-bold' : 'font-semibold')} title={title}>
                {title}
              </p>
              <div className="mt-0.5 flex items-center gap-1.5 text-xs text-slate-600">{detail}</div>
            </button>
          </li>
        )
      })}
    </ul>
  )
}
