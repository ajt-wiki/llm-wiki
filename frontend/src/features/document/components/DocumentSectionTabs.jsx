import { NavLink } from 'react-router-dom'
import { SectionTabs } from '@/components/layout/SectionBar'
import { cn } from '@/shared/lib/cn'
import { useDocuments } from '../queries'
import { SOURCE_DOCUMENTS } from '../sourceDocuments'

// 문서 관리의 화면을 오가는 탭.
export default function DocumentSectionTabs() {
  const { data: sources } = useDocuments({ page: 1, size: 1, ...SOURCE_DOCUMENTS })
  return (
    <SectionTabs
      label="문서 관리 화면"
      tabs={[
        { to: '/admin/documents', label: '올리기', end: true },
        { to: '/admin/documents/source', label: '원본 문서', count: sources?.totalCount },
        { to: '/admin/documents/summaries', label: '요약 목록' },
        { to: '/admin/documents/deleted', label: '지운 자료' },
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
