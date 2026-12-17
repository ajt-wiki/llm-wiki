import { Link, NavLink } from 'react-router-dom'
import { ChevronLeft } from 'lucide-react'
import { cn } from '@/shared/lib/cn'

const TAB = 'focus-ring flex h-11 shrink-0 items-center gap-1.5 transition-colors'
const tabClass = (active) =>
  cn(
    TAB,
    active
      ? 'font-bold text-slate-900 shadow-[inset_0_-2px_0_var(--color-primary-600)]'
      : 'font-medium text-slate-600 hover:text-slate-900',
  )

/** 상단바 바로 아래에 붙는 줄. 화면 폭 전체에 긋는다(음수 여백은 AppShell 의 여백만큼). */
export default function SectionBar({ as: Tag = 'div', className, children, ...props }) {
  return (
    <Tag
      className={cn(
        '-mx-6 -mt-6 mb-5 flex min-h-11 items-center gap-6 overflow-x-auto border-b border-slate-200 px-6 text-sm whitespace-nowrap',
        className,
      )}
      {...props}
    >
      {children}
    </Tag>
  )
}

/**
 * 화면 위쪽의 탭. `to` 가 있으면 다른 화면으로 가는 링크, `value` 가 있으면 지금 목록을 거르는 단추다.
 * 개수를 아직 모르면 비워 둔다. 0은 적는다.
 */
export function SectionTabs({ label, tabs, value, onChange, children }) {
  return (
    <SectionBar as="nav" aria-label={label}>
      {tabs.map((tab) => {
        const content = (
          <>
            {tab.label}
            {tab.count != null && <span className="tabular-nums">{tab.count}</span>}
          </>
        )
        return tab.to ? (
          <NavLink key={tab.to} to={tab.to} end={tab.end} className={({ isActive }) => tabClass(isActive)}>
            {content}
          </NavLink>
        ) : (
          <button
            key={tab.value}
            type="button"
            onClick={() => onChange(tab.value)}
            className={tabClass(tab.value === value)}
            aria-pressed={tab.value === value}
          >
            {content}
          </button>
        )
      })}
      {children && <div className="ml-auto flex shrink-0 items-center gap-4">{children}</div>}
    </SectionBar>
  )
}

/** 목록으로 돌아가는 링크. 상세 화면의 윗줄 맨 앞에 둔다. */
export function BackLink({ to, children }) {
  return (
    <Link
      to={to}
      className="focus-ring -ml-1 inline-flex h-8 shrink-0 items-center gap-1 rounded-sm font-medium text-slate-600 hover:text-slate-900"
    >
      <ChevronLeft className="size-4" />
      {children}
    </Link>
  )
}
