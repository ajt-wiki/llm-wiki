import { Outlet, useLocation } from 'react-router-dom'
import { ArrowRight } from 'lucide-react'
import Logo from '@/components/ui/Logo'
import { useDocumentTitle } from '@/shared/lib/documentTitle'

// 왼쪽 그림에 쓰는 파일 이름. 자료가 정리되지 않은 회사에서 흔히 보는 이름들이다.
const SCATTERED = [
  { name: '취업규칙_최종.pdf', tilt: '-rotate-2 translate-x-2.5' },
  { name: '연차안내(수정)2.docx', tilt: 'rotate-2 -translate-x-1' },
  { name: '휴가공지_진짜최종.pdf', tilt: '-rotate-1 translate-x-4' },
  { name: '2025 휴가 정리.txt', tilt: 'rotate-2' },
]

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
      <div className="hidden w-1/2 flex-col bg-rail px-14 py-11 lg:flex">
        <div className="flex items-center gap-3">
          <Logo className="size-9" />
          <span className="text-2xl font-extrabold tracking-tight text-primary-800">AJT</span>
        </div>
        <div className="my-auto py-10">
          <p className="text-4xl leading-snug font-extrabold tracking-tight text-primary-800">
            흩어진 회사 자료를
            <br />
            위키 하나로 정리합니다
          </p>
          <div className="mt-9 flex items-center gap-7" aria-hidden="true">
            <ul className="space-y-2.5">
              {SCATTERED.map(({ name, tilt }) => (
                <li
                  key={name}
                  className={`w-max rounded-md bg-white px-4 py-2.5 text-sm font-medium text-slate-800 ${tilt}`}
                >
                  {name}
                </li>
              ))}
            </ul>
            <ArrowRight className="size-6 shrink-0 text-slate-600" />
            <div className="w-max">
              <span className="inline-block rounded-t-md bg-primary-600 px-3 pt-1 pb-0.5 text-xs font-bold text-white">
                인사 규정
              </span>
              <div className="rounded-lg rounded-tl-none bg-white px-6 py-5">
                <p className="text-xl font-extrabold text-slate-900">휴가 규정</p>
                <p className="mt-0.5 text-sm text-slate-500">근거 문서 4개</p>
              </div>
            </div>
          </div>
        </div>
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
