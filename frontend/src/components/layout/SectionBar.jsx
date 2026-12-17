import { useContext } from 'react'
import { createPortal } from 'react-dom'
import { Link, NavLink } from 'react-router-dom'
import { ChevronLeft } from 'lucide-react'
import { cn } from '@/shared/lib/cn'
import { listAddress } from '@/shared/lib/listAddress'
import { SectionBarSlot } from './SectionBarSlot'

const TAB = 'focus-ring-inset flex h-11 shrink-0 items-center gap-1.5 transition-colors'
const tabClass = (active) =>
  cn(
    TAB,
    active
      ? 'font-bold text-slate-900 shadow-[inset_0_-2px_0_var(--color-primary-600)]'
      : 'font-medium text-slate-600 hover:text-slate-900',
  )

/** 상단바 바로 아래에 붙는 줄. 본문을 내려도 그 자리에 남는다. */
export default function SectionBar({ as: Tag = 'div', className, children, ...props }) {
  const slot = useContext(SectionBarSlot)
  const bar = (
    <Tag
      className={cn(
        'no-scrollbar flex min-h-11 items-center gap-6 overflow-x-auto border-b border-slate-200 px-6 text-sm whitespace-nowrap',
        className,
      )}
      {...props}
    >
      {children}
    </Tag>
  )
  return slot ? createPortal(bar, slot) : bar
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

/** 목록으로 돌아가는 링크. 상세 화면의 윗줄 맨 앞에 둔다. 찾던 조건이 있으면 그대로 돌아간다. */
export function BackLink({ to, children }) {
  return (
    <Link
      to={listAddress(to)}
      className="focus-ring -ml-1 inline-flex h-8 shrink-0 items-center gap-1 rounded-sm font-medium text-slate-600 hover:text-slate-900"
    >
      <ChevronLeft className="size-4" />
      {children}
    </Link>
  )
}
