import CheckChip from '@/components/ui/CheckChip'

// 공간 여러 개를 고르는 칸.
export default function SpaceCheckList({ spaces, selected, onChange }) {
  if (spaces.length === 0) {
    return <p className="text-sm text-slate-600">아직 만든 공간이 없습니다.</p>
  }
  return (
    <div className="flex flex-wrap gap-2">
      {spaces.map((space) => {
        const on = selected.includes(space.scopeKey)
        return (
          <CheckChip
            key={space.scopeKey}
            checked={on}
            label={space.name}
            onChange={() =>
              onChange(on ? selected.filter((key) => key !== space.scopeKey) : [...selected, space.scopeKey])
            }
          />
        )
      })}
    </div>
  )
}
