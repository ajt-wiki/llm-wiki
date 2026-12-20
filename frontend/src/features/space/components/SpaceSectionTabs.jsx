import { SectionTabs } from '@/components/layout/SectionBar'
import { useAuth } from '@/hooks/useAuth'

// 내 공간과 「공간 찾기」를 오가는 탭. 최고관리자의 목록에는 모든 공간이 있다.
export default function SpaceSectionTabs() {
  const { isSuperAdmin } = useAuth()
  return (
    <SectionTabs
      label="공간 화면"
      tabs={[
        { to: '/spaces', label: isSuperAdmin ? '모든 공간' : '내 공간', end: true },
        { to: '/spaces/find', label: '공간 찾기' },
      ]}
    />
  )
}
