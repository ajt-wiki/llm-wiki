import {
  Home,
  BookOpen,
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
  { to: '/my-documents', label: '내 자료', icon: FolderOpen },
  { to: '/spaces', label: '공간', icon: Layers },
  { to: '/inquiries', label: '문의하기', icon: MessageSquare },
]

// 공간을 하나라도 관리하면 보이는 메뉴. 자주 처리할 일을 위에 둔다.
const MANAGER_ITEMS = [
  { to: '/admin/reviews', label: '자료 승인', icon: ClipboardCheck },
  { to: '/admin/documents', label: '문서 관리', icon: FileText },
  { to: '/admin/schedules', label: '일정 관리', icon: CalendarDays },
  { to: '/admin/inquiries', label: '담당 문의', icon: Inbox },
  { to: '/admin/users', label: '직원', icon: Users, activePaths: ['/admin/signup-requests'] },
  { to: '/admin/activity', label: '활동 기록', icon: History },
]

const SUPER_ADMIN_ITEMS = [
  { to: '/admin/departments', label: '부서 관리', icon: Building2 },
  { to: '/admin/storage', label: '저장 공간', icon: HardDrive },
]

/** 사이드바 메뉴를 묶음별로 돌려준다. 묶음 사이에는 구분선이 들어간다. */
export function navGroupsFor({ isSuperAdmin, managesAnySpace }) {
  const groups = [MEMBER_ITEMS]
  if (managesAnySpace) {
    groups.push(isSuperAdmin ? [...MANAGER_ITEMS, ...SUPER_ADMIN_ITEMS] : MANAGER_ITEMS)
  }
  return groups
}

// 브레드크럼/타이틀용 경로 라벨. 세그먼트 경로 → 사람이 읽는 라벨.
export const ROUTE_LABELS = {
  '/': '홈',
  '/wiki': '위키',
  '/my-documents': '내 자료',
  '/spaces': '공간',
  '/inquiries': '문의 사항',
  '/inquiries/new': '문의 작성',
  '/schedules': '일정',
  '/me': '내 정보',
  '/settings': '설정',
  '/admin': '관리자',
  '/admin/users': '직원',
  '/admin/reviews': '자료 승인',
  '/admin/activity': '활동 기록',
  '/admin/signup-requests': '가입 승인 관리',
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
  if (pathname === '/admin/documents') return '업로드'
  if (pathname === '/admin/documents/source') return '원본 문서'
  if (pathname === '/admin/documents/summaries') return '요약 목록'
  if (/^\/admin\/documents\/source\/[^/]+$/.test(pathname)) return '원본 문서 상세'
  if (/^\/admin\/documents\/jobs\/[^/]+\/progress$/.test(pathname)) return 'AI 작업 처리 중'
  if (/^\/admin\/documents\/jobs\/[^/]+\/summary$/.test(pathname)) return 'AI 작업 요약'
  if (/^\/admin\/documents\/jobs\/[^/]+$/.test(pathname)) return 'AI 작업 대기'
  if (pathname === '/admin/documents/categories') return '카테고리 관리'
  if (/^\/wiki\/[^/]+$/.test(pathname)) return '위키'
  if (/^\/spaces\/[^/]+$/.test(pathname)) return '공간 구성원'
  return ROUTE_LABELS[pathname] ?? 'AJT'
}

// 큰 제목 위에 작게 나오는 경로 문구.
export function getPageEyebrow(pathname) {
  if (pathname === '/me') return 'AJT / 계정'
  if (pathname === '/my-documents') return 'AJT / 자료'
  if (pathname === '/spaces' || pathname.startsWith('/spaces/')) return 'AJT / 공간'
  if (pathname === '/admin/reviews') return 'AJT / 문서 관리'
  if (pathname === '/admin/activity') return 'AJT / 조직 관리'
  if (pathname === '/admin/users') return 'AJT / 조직 관리'
  if (pathname === '/admin/departments') return 'AJT / 조직 관리'
  if (pathname === '/admin/storage') return 'AJT / 문서 관리'
  if (pathname === '/admin/signup-requests') return 'AJT / 직원'
  if (pathname === '/admin/inquiries') return 'AJT / 지원 관리'
  if (
    pathname === '/admin/documents' ||
    pathname === '/admin/documents/source' ||
    pathname === '/admin/documents/summaries' ||
    pathname === '/admin/documents/categories'
  )
    return 'AJT / 문서 관리'
  if (pathname.startsWith('/admin/documents')) return 'AJT / 업무 자동화'
  if (pathname === '/admin/schedules') return 'AJT / 일정 관리'
  if (pathname === '/wiki' || pathname.startsWith('/wiki/')) return 'AJT / 지식 관리'
  if (/^\/admin\/inquiries\/[^/]+$/.test(pathname)) return 'AJT / 문의 관리'
  if (/^\/admin\/users\/[^/]+\/edit$/.test(pathname)) return 'AJT / 직원 상세'
  if (/^\/admin\/users\/[^/]+$/.test(pathname)) return 'AJT / 직원'
  return null
}
