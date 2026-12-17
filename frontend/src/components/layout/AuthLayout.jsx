import { Outlet, useLocation } from 'react-router-dom'
import Logo from '@/components/ui/Logo'
import AuthScene from '@/components/authScene/AuthScene'
import { useDocumentTitle } from '@/shared/lib/documentTitle'

const TITLES = {
  '/signup': '회원가입',
  '/password/find': '비밀번호 찾기',
  '/password/reset': '새 비밀번호 정하기',
}

// 인증 화면(로그인/회원가입/비밀번호) 공통 레이아웃.
// 왼쪽은 이 서비스가 하는 일을 보여 주는 그림, 오른쪽은 폼이다. 좁은 화면에서는 폼만 남긴다.
export default function AuthLayout() {
  const { pathname } = useLocation()
  useDocumentTitle(TITLES[pathname] ?? '로그인')
  return (
    <div className="flex min-h-screen bg-white">
      {/* 회원가입처럼 폼이 긴 화면에서도 그림은 창 높이에 맞춰 그대로 둔다. */}
      <div className="sticky top-0 hidden h-screen w-1/2 flex-col overflow-hidden bg-rail px-10 pt-11 short:pt-7 lg:flex xl:px-14">
        <div className="flex items-center gap-3">
          <Logo className="size-9" />
          <span className="text-2xl font-extrabold tracking-tight text-primary-800">AJT</span>
        </div>
        <AuthScene />
      </div>

      <div className="flex w-full items-center justify-center px-6 py-12 lg:w-1/2">
        <div className="w-full max-w-sm">
          <Logo className="mb-8 size-10 lg:hidden" />
          <Outlet />
        </div>
      </div>
    </div>
  )
}
