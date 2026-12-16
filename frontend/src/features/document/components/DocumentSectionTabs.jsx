import { NavLink } from 'react-router-dom'
import { cn } from '@/shared/lib/cn'
import { useAiJobs, useDocuments } from '../queries'
import { SOURCE_DOCUMENTS } from '../sourceDocuments'

const TERMINAL_STATUSES = new Set(['completed', 'failed', 'cancelled'])

const TABS = [
  { to: '/admin/documents', label: '업로드', end: true },
  { to: '/admin/documents/source', label: '원본 문서', count: 'sources' },
  { to: '/admin/documents/summaries', label: '요약 목록', count: 'summaries' },
]

// 문서 관리의 세 화면을 오가는 탭. 위쪽 줄에 붙여 화면 폭 전체에 긋는다(음수 여백은 AppShell 의 여백만큼).
export default function DocumentSectionTabs() {
  const { data: sources } = useDocuments({ page: 1, size: 1, ...SOURCE_DOCUMENTS })
  const { data: jobs } = useAiJobs({ page: 1, size: 20 })
  const counts = {
    sources: sources?.totalCount,
    // 요약 목록이 보여주는 것과 같은 수 — 종료된 작업 회차의 개수다.
    summaries: jobs?.items?.filter((job) => TERMINAL_STATUSES.has(job.status)).length,
  }

  return (
    <nav
      aria-label="문서 관리 화면"
      className="-mx-6 -mt-6 flex items-center gap-6 overflow-x-auto border-b border-slate-200 px-6 text-sm whitespace-nowrap"
    >
      {TABS.map((tab) => (
        <NavLink
          key={tab.to}
          to={tab.to}
          end={tab.end}
          className={({ isActive }) =>
            cn(
              'focus-ring flex h-11 items-center gap-1.5 transition-colors',
              isActive
                ? 'font-bold text-slate-900 shadow-[inset_0_-2px_0_var(--color-primary-600)]'
                : 'font-medium text-slate-600 hover:text-slate-900',
            )
          }
        >
          {tab.label}
          {counts[tab.count] != null && <span className="tabular-nums">{counts[tab.count]}</span>}
        </NavLink>
      ))}
      <NavLink
        to="/admin/documents/categories"
        className="focus-ring ml-auto flex h-11 items-center rounded-sm font-medium text-slate-600 hover:text-slate-900"
      >
        카테고리 관리
      </NavLink>
    </nav>
  )
}
