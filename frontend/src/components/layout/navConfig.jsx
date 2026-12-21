import {
  Home,
  BookOpen,
  Calendar,
  MessageSquare,
  Users,
  Building2,
  Inbox,
  FileText,
  FolderOpen,
  CalendarDays,
  ClipboardCheck,
  HardDrive,
  History,
  Layers,
} from 'lucide-react'

// 누구나 쓰는 메뉴. 공간 관리자도 자료를 올리고 문의를 쓰는 구성원이라 똑같이 보인다.
const MEMBER_ITEMS = [
  { to: '/', label: '홈', icon: Home, end: true },
  { to: '/wiki', label: '위키', icon: BookOpen },
  { to: '/calendar', label: '달력', icon: Calendar },
  { to: '/my-documents', label: '내 자료', icon: FolderOpen, badgeLabel: '반려된 자료' },
  { to: '/spaces', label: '공간', icon: Layers, badgeLabel: '들어가기 요청' },
  { to: '/inquiries', label: '문의하기', icon: MessageSquare, badgeLabel: '새 답변' },
]

// 공간을 하나라도 관리하면 보이는 메뉴. 자주 처리할 일을 위에 둔다.
// superAdminOnly: 최고관리자에게만 보인다. 직원 목록은 공간 관리자에게는 누를 것이 없는 목록이었다 —
// 공간에 사람을 넣는 일은 「공간」 화면의 「사람 넣기」에서 찾아 넣는다.
const MANAGER_ITEMS = [
  { to: '/admin/reviews', label: '자료 승인', icon: ClipboardCheck },
  { to: '/admin/documents', label: '문서 관리', icon: FileText },
  { to: '/admin/schedules', label: '일정 관리', icon: CalendarDays },
  { to: '/admin/inquiries', label: '담당 문의', icon: Inbox },
  { to: '/admin/users', label: '직원', icon: Users, activePaths: ['/admin/signup-requests'], superAdminOnly: true },
  { to: '/admin/activity', label: '활동 기록', icon: History },
]

const SUPER_ADMIN_ITEMS = [
  { to: '/admin/departments', label: '부서 관리', icon: Building2 },
  { to: '/admin/storage', label: '저장 공간', icon: HardDrive },
]

/** 사이드바 메뉴를 이름 붙은 묶음으로 돌려준다. 누구나 쓰는 첫 묶음에는 이름이 없다. */
export function navGroupsFor({ isSuperAdmin, managesAnySpace }) {
  const groups = [{ label: null, items: MEMBER_ITEMS }]
  if (managesAnySpace) {
    groups.push({ label: '관리', items: MANAGER_ITEMS.filter((item) => isSuperAdmin || !item.superAdminOnly) })
    if (isSuperAdmin) groups.push({ label: '회사 설정', items: SUPER_ADMIN_ITEMS })
  }
  return groups
}

// 브레드크럼/타이틀용 경로 라벨. 세그먼트 경로 → 사람이 읽는 라벨.
export const ROUTE_LABELS = {
  '/': '홈',
  '/wiki': '위키',
  '/search': '찾은 결과',
  '/calendar': '달력',
  '/my-documents': '내 자료',
  '/spaces': '공간',
  '/spaces/find': '공간 찾기',
  '/inquiries': '문의하기',
  '/inquiries/new': '문의 쓰기',
  '/schedules': '일정',
  '/me': '내 정보',
  '/settings': '설정',
  '/admin': '관리자',
  '/admin/users': '직원',
  '/admin/reviews': '자료 승인',
  '/admin/activity': '활동 기록',
  '/admin/signup-requests': '직원',
  '/admin/departments': '부서 관리',
  '/admin/storage': '저장 공간',
  '/admin/inquiries': '담당 문의',
  '/admin/documents': '문서 관리',
  '/admin/documents/summaries': '문서 관리',
  '/admin/schedules': '일정 관리',
}

// 상단바의 큰 페이지 제목입니다.
// 동적 경로(:userId)는 실제 URL을 보고 가장 구체적인 화면명으로 변환합니다.
export function getPageTitle(pathname) {
  if (/^\/admin\/users\/[^/]+\/edit$/.test(pathname)) return '직원 정보 수정'
  if (/^\/admin\/users\/[^/]+$/.test(pathname)) return '직원 상세'
  if (/^\/admin\/inquiries\/[^/]+$/.test(pathname)) return '문의 상세'
  if (pathname === '/admin/documents/source') return '문서 관리'
  if (/^\/admin\/documents\/source\/[^/]+$/.test(pathname)) return '원본 문서 상세'
  if (/^\/admin\/documents\/jobs\/[^/]+\/progress$/.test(pathname)) return 'AI 작업 처리 중'
  if (/^\/admin\/documents\/jobs\/[^/]+\/summary$/.test(pathname)) return 'AI 작업 요약'
  if (/^\/admin\/documents\/jobs\/[^/]+$/.test(pathname)) return 'AI 작업 대기'
  if (pathname === '/admin/documents/categories') return '카테고리 관리'
  if (/^\/wiki\/[^/]+$/.test(pathname)) return '위키'
  if (pathname === '/spaces/find') return '공간 찾기'
  if (/^\/spaces\/[^/]+$/.test(pathname)) return '공간 구성원'
  return ROUTE_LABELS[pathname] ?? 'AJT'
}
