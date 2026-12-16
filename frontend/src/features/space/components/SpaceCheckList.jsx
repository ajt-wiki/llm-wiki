import { cn } from '@/shared/lib/cn'

// 공간 여러 개를 고르는 버튼 묶음.
export default function SpaceCheckList({ spaces, selected, onChange }) {
  if (spaces.length === 0) {
    return <p className="text-sm text-slate-400">아직 만든 공간이 없습니다.</p>
  }
  return (
    <div className="flex flex-wrap gap-2">
      {spaces.map((space) => {
        const on = selected.includes(space.scopeKey)
        return (
          <button
            key={space.scopeKey}
            type="button"
            aria-pressed={on}
            className={cn(
              'focus-ring rounded-full border px-3 py-1.5 text-xs font-medium',
              on
                ? 'border-primary-300 bg-primary-50 text-primary-700'
                : 'border-slate-200 bg-white text-slate-600 hover:bg-slate-50',
            )}
            onClick={() =>
              onChange(on ? selected.filter((key) => key !== space.scopeKey) : [...selected, space.scopeKey])
            }
          >
            {space.name}
          </button>
        )
      })}
    </div>
  )
}
