import { useLocation, useNavigate, useSearchParams } from 'react-router-dom'
import { Menu } from 'lucide-react'
import { cn } from '@/shared/lib/cn'
import { useAuth } from '@/hooks/useAuth'
import Avatar from '@/components/ui/Avatar'
import TopSearch from '@/features/search/components/TopSearch'
import Breadcrumb from './Breadcrumb'
import { getPageTitle } from './navConfig'

// 상단 헤더. (모바일) 메뉴 버튼 + 화면 제목 + 찾기 칸 + 프로필.
// 되돌아갈 목록이 있는 문의 화면에서만 제목 위에 경로를 보여준다. 다른 화면의 위치는
// 사이드바가 이미 알려 주므로 같은 말을 되풀이하지 않는다.
// 홈에는 한가운데에 큰 찾기 칸이 있어 제목도 작은 찾기 칸도 두지 않는다.
// assistant: 찾기 칸 옆에 두는 AI 대화 단추(AppShell 이 화면을 보고 정한다).
export default function TopBar({ onOpenNav, assistant }) {
  const { user } = useAuth()
  const navigate = useNavigate()
  const { pathname } = useLocation()
  const [params] = useSearchParams()
  const home = pathname === '/'
  const query = pathname === '/search' ? (params.get('q') ?? '') : ''

  return (
    <header
      className={cn(
        'flex h-[60px] shrink-0 items-center gap-3 px-4 sm:px-6',
        !home && 'border-b border-slate-200',
      )}
    >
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
      {!home && (
        <>
          <div className="min-w-0">
            {pathname.startsWith('/inquiries/') && <Breadcrumb />}
            <h1 className="truncate text-lg font-bold tracking-tight text-slate-900">
              {getPageTitle(pathname)}
            </h1>
          </div>
          <TopSearch query={query} />
          {assistant}
        </>
      )}
      <button
        type="button"
        onClick={() => navigate('/me')}
        className={cn(
          'focus-ring -mr-2 flex shrink-0 items-center gap-2.5 rounded-lg px-2 py-1.5 text-left transition-colors hover:bg-slate-100',
          home && 'ml-auto',
        )}
        aria-label="내 정보로 이동"
      >
        <Avatar name={user?.name} size="sm" />
        {/* 좁은 화면에서는 이름/부서 텍스트를 숨겨 헤더가 넘치지 않게 한다(아바타는 유지). */}
        <span className="hidden max-w-[14rem] truncate text-sm font-semibold text-slate-900 sm:block">
          {user?.name}
          {user?.department?.name && (
            <span className="ml-2 text-xs font-normal text-slate-500">{user.department.name}</span>
          )}
        </span>
      </button>
    </header>
  )
}
