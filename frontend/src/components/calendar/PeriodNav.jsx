import { ChevronLeft, ChevronRight } from 'lucide-react'
import { Button } from '@/components/ui'

const ARROW = 'focus-ring grid size-8 place-items-center rounded-lg text-slate-600 hover:bg-slate-100 hover:text-slate-900'

/** 보고 있는 기간과 앞뒤로 옮기는 단추. unit 은 '달' 또는 '주'. */
export default function PeriodNav({ label, unit = '달', onMove, onToday }) {
  return (
    <div className="flex shrink-0 items-center gap-1">
      <h2 className="mr-1 text-base font-bold whitespace-nowrap text-slate-900 tabular-nums">{label}</h2>
      <button type="button" onClick={() => onMove(-1)} className={ARROW} aria-label={`이전 ${unit}`}>
        <ChevronLeft className="size-4" />
      </button>
      <button type="button" onClick={() => onMove(1)} className={ARROW} aria-label={`다음 ${unit}`}>
        <ChevronRight className="size-4" />
      </button>
      <Button size="sm" variant="outline" className="ml-1" onClick={onToday}>
        오늘
      </Button>
    </div>
  )
}
