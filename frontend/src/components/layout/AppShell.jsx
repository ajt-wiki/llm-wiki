import { useEffect, useState } from 'react'
import { Outlet, useLocation } from 'react-router-dom'
import Sidebar from './Sidebar'
import TopBar from './TopBar'
import { SectionBarSlot } from './SectionBarSlot'
import { getPageTitle } from './navConfig'
import { useDocumentTitle } from '@/shared/lib/documentTitle'
import { rememberAddress } from '@/shared/lib/listAddress'
import ChatAssistant from '@/features/chat/components/ChatAssistant'
import AiJobQueueProvider from '@/features/document/AiJobQueueProvider'
import AiJobCompletionNotifier from '@/features/document/AiJobCompletionNotifier'

// 로그인 이후 공통 셸: 좌측 사이드바 + 상단바 + 메인 콘텐츠.
//
// 본문은 폭 상한 없이 가용 폭을 전부 쓴다(각 페이지가 유동 비율로 배치). 사이드바를 접으면
// 그만큼 본문이 넓어져 박스들이 재배치된다.
//
// **작업 화면(위키)은 스크롤 처리만 다르다.** 위키는 열 세 개(문서 트리·본문·AI 편집)가
// 각자 스크롤하는 작업 화면이라 셸이 통째로 스크롤하면 안 된다. 그래서 위키는
// `overflow-hidden` 으로 두고 페이지가 자기 높이·스크롤을 직접 관리한다. 나머지 화면은
// 일반 문서 흐름이라 셸(main)이 세로로 스크롤한다.
const WORKSPACE_PATHS = ['/wiki']

// 홈과 찾은 결과에는 AI 대화 단추를 두지 않는다 — 화면 한가운데의 찾기 칸이 같은 일을 한다.
// 나머지 화면에서는 상단바에 둔다. 화면 구석에 띄우면 표의 마지막 줄과 전송 버튼을 가린다.
const WITHOUT_ASSISTANT = ['/', '/search']

export default function AppShell() {
  const location = useLocation()
  const { pathname } = location
  const workspace = WORKSPACE_PATHS.some(
    (path) => pathname === path || pathname.startsWith(`${path}/`),
  )

  // 위키는 화면 이름 대신 위키 이름을 적는다(WikiPage).
  useDocumentTitle(workspace ? undefined : getPageTitle(pathname))
  useEffect(() => rememberAddress(location), [location])

  const [sectionBarSlot, setSectionBarSlot] = useState(null)

  // 모바일(md 미만) 사이드바 드로어 열림 상태. 페이지를 옮기면 닫는다(S15P11B106-234).
  const [mobileNavOpen, setMobileNavOpen] = useState(false)
  useEffect(() => {
    setMobileNavOpen(false)
  }, [pathname])

  // AI 작업 대기 목록은 셸이 들고 있는다 — 문서 관리를 벗어나도 올린 파일이 남아야 한다
  // (S15P11B106-230). 로그인 사용자에게만 필요하고 로그아웃하면 셸과 함께 사라진다.
  return (
    <AiJobQueueProvider>
      <AiJobCompletionNotifier />
      <div className="flex h-screen overflow-hidden bg-ground">
        <Sidebar
          collapsible
          mobileOpen={mobileNavOpen}
          onMobileClose={() => setMobileNavOpen(false)}
        />
        <div className="flex min-w-0 flex-1 flex-col">
          <TopBar
            onOpenNav={() => setMobileNavOpen(true)}
            assistant={WITHOUT_ASSISTANT.includes(pathname) ? null : <ChatAssistant />}
          />
          {workspace ? (
            <main className="min-h-0 flex-1 overflow-hidden">
              <Outlet />
            </main>
          ) : (
            <>
              <div ref={setSectionBarSlot} className="shrink-0" />
              {/* 오른쪽은 스크롤바 자리(8px)를 더해 위쪽 줄과 같은 24px 이 된다. */}
              <main className="page-scroll min-h-0 flex-1">
                <div className="pt-6 pr-4 pb-12 pl-6">
                  <SectionBarSlot value={sectionBarSlot}>
                    <Outlet />
                  </SectionBarSlot>
                </div>
              </main>
            </>
          )}
        </div>
      </div>
    </AiJobQueueProvider>
  )
}
