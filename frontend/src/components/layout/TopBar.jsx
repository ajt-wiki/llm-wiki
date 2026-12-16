import { useLocation, useNavigate } from 'react-router-dom'
import { Menu } from 'lucide-react'
import { useAuth } from '@/hooks/useAuth'
import { ROLE_LABELS } from '@/shared/constants/enums'
import Avatar from '@/components/ui/Avatar'
import Breadcrumb from './Breadcrumb'
import { getPageTitle } from './navConfig'

// 상단 헤더. (모바일) 메뉴 버튼 + 화면 제목 + 우측 프로필.
// 되돌아갈 목록이 있는 문의 화면에서만 제목 위에 경로를 보여준다. 다른 화면의 위치는
// 사이드바가 이미 알려 주므로 같은 말을 되풀이하지 않는다.
export default function TopBar({ onOpenNav }) {
  const { user, role } = useAuth()
  const navigate = useNavigate()
  const { pathname } = useLocation()
  const showTrail = pathname.startsWith('/inquiries/')

  return (
    <header className="flex h-[60px] shrink-0 items-center gap-3 border-b border-slate-200 bg-ground px-4 sm:px-6 xl:px-8">
      {/* 모바일(md 미만) 사이드바 열기. 데스크톱은 좌측 고정 사이드바가 있어 숨긴다. */}
      {onOpenNav && (
        <button
          type="button"
          onClick={onOpenNav}
          aria-label="메뉴 열기"
          className="focus-ring flex size-9 shrink-0 items-center justify-center rounded-lg text-slate-600 transition-colors hover:bg-slate-100 md:hidden"
        >
          <Menu className="size-5" />
        </button>
      )}
      <div className="min-w-0">
        {showTrail && <Breadcrumb />}
        <h1 className="truncate text-lg font-bold tracking-tight text-slate-900">
          {getPageTitle(pathname)}
        </h1>
      </div>
      <div className="ml-auto flex items-center">
        <button
          type="button"
          onClick={() => navigate('/me')}
          className="focus-ring flex items-center gap-2.5 rounded-lg px-2 py-1.5 text-left transition-colors hover:bg-slate-100"
          aria-label="내 정보로 이동"
        >
          <Avatar name={user?.name} size="sm" />
          {/* 좁은 화면에서는 이름/역할 텍스트를 숨겨 헤더가 넘치지 않게 한다(아바타는 유지). */}
          <div className="hidden leading-tight sm:block">
            <p className="max-w-[12rem] truncate text-sm font-semibold text-slate-800">{user?.name}</p>
            <p className="max-w-[12rem] truncate text-xs text-slate-400">
              {ROLE_LABELS[role] ?? role}
              {user?.department?.name ? `, ${user.department.name}` : ''}
            </p>
          </div>
        </button>
      </div>
    </header>
  )
}
