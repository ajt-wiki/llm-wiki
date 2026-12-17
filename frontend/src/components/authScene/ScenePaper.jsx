import { cn } from '@/shared/lib/cn'

// 장면마다 올라오는 종이 한 장. 서류철처럼 이름표(색인 탭)가 위로 나와 있고 아래는 창 밖으로 이어진다.
export default function ScenePaper({ tab, tabClassName }) {
  return (
    <div className="scene-paper absolute inset-0">
      <span
        className={cn(
          'absolute bottom-full rounded-t-lg bg-primary-600 px-4 pt-1.5 pb-1 text-sm font-bold text-white',
          tabClassName,
        )}
      >
        {tab}
      </span>
      <div className={cn('h-full rounded-t-lg bg-white', tabClassName?.includes('left-0') && 'rounded-tl-none')} />
    </div>
  )
}
