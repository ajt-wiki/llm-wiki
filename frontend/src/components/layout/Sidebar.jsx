import { useEffect, useRef, useState } from 'react'
import { NavLink, useLocation, useMatch, useNavigate } from 'react-router-dom'
import { LogOut, PanelLeftClose, PanelLeftOpen, X } from 'lucide-react'
import { cn } from '@/shared/lib/cn'
import { useAuth } from '@/hooks/useAuth'
import Logo from '@/components/ui/Logo'
import { useDialog } from '@/components/ui/useDialog'
import { navGroupsFor } from './navConfig'
import { useWaitingCounts } from './useWaitingCounts'

// 사용자가 직접 접거나 편 상태만 저장한다. 예전 키(sidebar-expanded)는 아무것도 누르지 않은
// 사람에게도 '접힘'을 저장했기 때문에 읽지 않는다.
const STORAGE_KEY = 'sidebar-collapsed'

const loadCollapsed = () => globalThis.localStorage?.getItem(STORAGE_KEY) === 'true'

// 좌측 사이드바. 관리하는 공간이 있으면 관리 메뉴가 아래에 더해진다.
//
// 지금 보는 메뉴는 서류철의 색인 탭처럼 본문 바탕과 이어진다(nav-tab, index.css).
//
// **반응형(S15P11B106-234).**
//   - `md` 이상: 좌측 고정 열. 접기 가능(`collapsible`)이면 사용자가 토글해 아이콘 레일(56px)↔펼침(220px).
//     화면에 따라 저절로 접거나 펴지 않는다. 누를 때마다 메뉴 위치가 바뀌면 다음 메뉴를 찾기 어렵다.
//   - `md` 미만: 고정 열을 숨기고, 상단바 햄버거로 여는 오프캔버스 드로어로 표시한다(본문을 밀지 않음).
//     드로어는 항상 펼친 모습이며 바깥/Esc/메뉴 선택 시 닫힌다.
// 모서리 둥글기는 IDLE 에만 준다. ITEM 에 두면 nav-tab 의 모서리를 덮어써 오른쪽이 잘려 보인다.
const ITEM = 'focus-ring flex h-9 items-center text-sm transition-colors short:h-[30px]'
const IDLE = 'rounded-lg font-medium text-slate-700 hover:bg-white/60 hover:text-slate-900'

function NavItem({ item, waiting = 0, collapsed, onNavigate }) {
  const Icon = item.icon
  // 관리자 메뉴의 숫자는 기다리는 일, 직원 메뉴의 숫자는 새 답변·반려된 자료처럼 메뉴마다 뜻을 적는다.
  const badge = item.badgeLabel ?? '기다리는 일'
  // 다 세지 못한 수는 「100+」처럼 글로 온다.
  const hasWaiting = typeof waiting === 'string' ? waiting !== '' : waiting > 0
  const { pathname } = useLocation()
  const isRelatedPath = item.activePaths?.some(
    (path) => pathname === path || pathname.startsWith(`${path}/`),
  )
  const current = Boolean(useMatch({ path: item.to, end: Boolean(item.end) })) || Boolean(isRelatedPath)
  const ref = useRef(null)
  // 아주 낮은 화면에서는 메뉴가 안에서 밀린다. 지금 보는 메뉴는 늘 보이게 한다.
  useEffect(() => {
    if (current) ref.current?.scrollIntoView({ block: 'nearest' })
  }, [current])
  return (
    <NavLink
      ref={ref}
      to={item.to}
      end={item.end}
      onClick={onNavigate}
      title={collapsed ? item.label : undefined}
      aria-label={collapsed ? `${item.label}${hasWaiting ? `, ${badge} ${waiting}` : ''}` : undefined}
      className={({ isActive }) =>
        cn(
          ITEM,
          collapsed ? 'justify-center' : 'gap-2.5 px-2.5',
          isActive || isRelatedPath
            ? cn('nav-tab font-bold text-primary-800', collapsed ? 'pr-2' : 'pr-[22px]')
            : cn(IDLE, collapsed ? 'mr-2' : 'mr-3'),
        )
      }
    >
      <span className="relative shrink-0">
        <Icon className="size-[18px]" />
        {collapsed && hasWaiting && (
          <span className="absolute -top-1 -right-1 size-2 rounded-full bg-primary-600" />
        )}
      </span>
      {!collapsed && <span className="truncate">{item.label}</span>}
      {!collapsed && hasWaiting && (
        <>
          <span className="sr-only">, {badge}</span>
          <span className="ml-auto rounded-full bg-primary-600 px-1.5 text-xs leading-[18px] font-bold text-white tabular-nums">
            {waiting}
          </span>
        </>
      )}
    </NavLink>
  )
}

export default function Sidebar({ collapsible = false, mobileOpen = false, onMobileClose }) {
  const navigate = useNavigate()
  const { logout, isSuperAdmin, managesAnySpace } = useAuth()
  const groups = navGroupsFor({ isSuperAdmin, managesAnySpace })
  const waitingCounts = useWaitingCounts()

  const [userCollapsed, setUserCollapsed] = useState(loadCollapsed)
  const choose = (value) => {
    setUserCollapsed(value)
    globalThis.localStorage?.setItem(STORAGE_KEY, String(value))
  }

  const drawerRef = useDialog({ open: mobileOpen, onClose: onMobileClose })

  // 접을 수 없는(=드로어) 상황은 항상 펼친 모습으로 둔다.
  const collapsed = collapsible && userCollapsed

  const handleLogout = async () => {
    await logout()
    navigate('/login', { replace: true })
  }

  const brand = (
    <>
      <Logo className="size-7 shrink-0" />
      <span className="text-lg font-extrabold tracking-tight text-primary-800">AJT</span>
    </>
  )

  // 데스크톱 헤더: 접힘이면 로고 hover로 펼치기, 펼침이면 접기 토글.
  const desktopHeader = (
    <div className={cn('flex h-[60px] shrink-0 items-center', collapsed ? 'justify-center' : 'gap-2.5 pr-3 pl-5')}>
      {collapsed ? (
        <div className="group/logo relative flex size-9 items-center justify-center">
          <Logo className="size-7 transition-opacity group-focus-within/logo:opacity-0 group-hover/logo:opacity-0" />
          <button
            type="button"
            onClick={() => choose(false)}
            aria-label="사이드바 펼치기"
            title="사이드바 펼치기"
            className="focus-ring absolute inset-0 flex items-center justify-center rounded-lg bg-white/70 text-slate-700 opacity-0 transition-opacity group-hover/logo:opacity-100 focus-visible:opacity-100"
          >
            <PanelLeftOpen className="size-5" />
          </button>
        </div>
      ) : (
        <>
          {brand}
          {collapsible && (
            <button
              type="button"
              onClick={() => choose(true)}
              aria-label="사이드바 접기"
              title="사이드바 접기"
              className="focus-ring ml-auto flex size-8 shrink-0 items-center justify-center rounded-lg text-slate-500 transition-colors hover:bg-white/60 hover:text-slate-900"
            >
              <PanelLeftClose className="size-5" />
            </button>
          )}
        </>
      )}
    </div>
  )

  // 모바일 드로어 헤더: 브랜드 + 닫기.
  const mobileHeader = (
    <div className="flex h-[60px] shrink-0 items-center gap-2.5 pr-3 pl-5">
      {brand}
      <button
        type="button"
        onClick={onMobileClose}
        aria-label="메뉴 닫기"
        className="focus-ring ml-auto flex size-8 shrink-0 items-center justify-center rounded-lg text-slate-500 transition-colors hover:bg-white/60 hover:text-slate-900"
      >
        <X className="size-5" />
      </button>
    </div>
  )

  // 메뉴 + 로그아웃(공통 하단). isCollapsed=true면 아이콘만, onNavigate는 드로어에서 선택 시 닫기용.
  const body = (isCollapsed, onNavigate) => (
    <>
      <nav
        aria-label="주 메뉴"
        className={cn('no-scrollbar flex-1 overflow-x-hidden overflow-y-auto py-2', isCollapsed ? 'pl-2' : 'pl-3')}
      >
        {groups.map(({ label, items }) => (
          <div key={items[0].to} role="group" aria-label={label ?? undefined}>
            {label &&
              (isCollapsed ? (
                <hr className="my-2 mr-2 border-slate-300 short:my-1" />
              ) : (
                <p className="px-2.5 pt-4 pb-1 text-xs text-slate-600 short:pt-2 short:pb-0.5">{label}</p>
              ))}
            {items.map((item) => (
              <NavItem
                key={item.to}
                item={item}
                waiting={waitingCounts[item.to] ?? 0}
                collapsed={isCollapsed}
                onNavigate={onNavigate}
              />
            ))}
          </div>
        ))}
      </nav>
      <div className={cn('border-t border-slate-300/70 pt-2 pb-3 short:py-1', isCollapsed ? 'px-2' : 'px-3')}>
        <button
          type="button"
          onClick={handleLogout}
          title={isCollapsed ? '로그아웃' : undefined}
          aria-label={isCollapsed ? '로그아웃' : undefined}
          className={cn(ITEM, IDLE, 'w-full', isCollapsed ? 'justify-center' : 'gap-2.5 px-2.5')}
        >
          <LogOut className="size-[18px] shrink-0" />
          {!isCollapsed && <span className="whitespace-nowrap">로그아웃</span>}
        </button>
      </div>
    </>
  )

  return (
    <>
      {/* 데스크톱 고정 사이드바(md 이상) */}
      <aside
        className={cn(
          'hidden h-full shrink-0 flex-col bg-rail transition-[width] duration-200 md:flex',
          collapsed ? 'w-14' : 'w-[220px]',
        )}
      >
        {desktopHeader}
        {body(collapsed, undefined)}
      </aside>

      {/* 모바일 오프캔버스 드로어(md 미만) */}
      {mobileOpen && (
        <div className="fixed inset-0 z-50 md:hidden">
          <button
            type="button"
            aria-label="메뉴 닫기"
            onClick={onMobileClose}
            className="absolute inset-0 bg-slate-900/40"
          />
          <aside
            ref={drawerRef}
            role="dialog"
            aria-modal="true"
            aria-label="메뉴"
            tabIndex={-1}
            className="absolute inset-y-0 left-0 flex w-60 max-w-[85vw] flex-col bg-rail shadow-xl outline-none"
          >
            {mobileHeader}
            {body(false, onMobileClose)}
          </aside>
        </div>
      )}
    </>
  )
}
