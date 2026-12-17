import { Link } from 'react-router-dom'

export default function ForbiddenPage() {
  return (
    <div className="flex min-h-screen flex-col items-center justify-center gap-3 text-center">
      <h1 className="text-3xl font-bold">403</h1>
      <p className="text-slate-600">이 화면은 볼 권한이 없습니다. 필요하면 최고관리자에게 물어보세요.</p>
      <Link to="/" className="text-sm text-primary-600 hover:underline">
        홈으로 가기
      </Link>
    </div>
  )
}
