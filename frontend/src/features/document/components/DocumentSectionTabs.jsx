import { NavLink } from 'react-router-dom'
import { SectionTabs } from '@/components/layout/SectionBar'
import { cn } from '@/shared/lib/cn'
import { useAiJobs, useDocuments } from '../queries'
import { SOURCE_DOCUMENTS } from '../sourceDocuments'

const TERMINAL_STATUSES = new Set(['completed', 'failed', 'cancelled'])

// 문서 관리의 화면을 오가는 탭.
export default function DocumentSectionTabs() {
  const { data: sources } = useDocuments({ page: 1, size: 1, ...SOURCE_DOCUMENTS })
  const { data: jobs } = useAiJobs({ page: 1, size: 20 })
  return (
    <SectionTabs
      label="문서 관리 화면"
      tabs={[
        { to: '/admin/documents', label: '업로드', end: true },
        { to: '/admin/documents/source', label: '원본 문서', count: sources?.totalCount },
        {
          to: '/admin/documents/summaries',
          label: '요약 목록',
          // 요약 목록이 보여주는 것과 같은 수 — 종료된 작업 회차의 개수다.
          count: jobs?.items?.filter((job) => TERMINAL_STATUSES.has(job.status)).length,
        },
      ]}
    >
      <NavLink
        to="/admin/documents/categories"
        className={({ isActive }) =>
          cn(
            'focus-ring flex h-11 items-center',
            isActive
              ? 'font-bold text-slate-900 shadow-[inset_0_-2px_0_var(--color-primary-600)]'
              : 'font-medium text-slate-600 hover:text-slate-900',
          )
        }
      >
        카테고리 관리
      </NavLink>
    </SectionTabs>
  )
}
