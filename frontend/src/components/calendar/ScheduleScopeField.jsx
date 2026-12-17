import { cn } from '@/shared/lib/cn'
import { SCHEDULE_VISIBILITY } from '@/shared/constants/enums'
import { useAuth } from '@/hooks/useAuth'
import { useSpaces } from '@/features/space/queries'
import { publishableSpaces } from '@/features/schedule/scheduleSpaces'

function ScopeCheckbox({ checked, label, onChange }) {
  return (
    <label
      className={cn(
        'flex h-9 cursor-pointer items-center gap-2 rounded-lg border px-3 text-sm font-medium',
        checked
          ? 'border-primary-600 bg-primary-50 text-primary-800'
          : 'border-slate-300 text-slate-700 hover:bg-slate-50',
      )}
    >
      <input
        type="checkbox"
        checked={checked}
        onChange={onChange}
        className="focus-ring size-4 rounded border-slate-300 accent-primary-600"
      />
      {label}
    </label>
  )
}

// 일정 공개 범위. 전체 공개(최고관리자만) 아니면 공간 여러 개를 고른다.
export default function ScheduleScopeField({ visibilityType, scopeKeys, currentKeys, error, onChange }) {
  const { isSuperAdmin } = useAuth()
  const { data: spaces = [] } = useSpaces()
  const isAll = visibilityType === SCHEDULE_VISIBILITY.ALL

  function toggleSpace(key) {
    onChange({
      visibilityType: SCHEDULE_VISIBILITY.SPACE,
      scopeKeys: scopeKeys.includes(key) ? scopeKeys.filter((item) => item !== key) : [...scopeKeys, key],
    })
  }

  return (
    <div className="space-y-1.5">
      <p className="text-sm font-medium text-slate-700">
        누구의 달력에 보일까요<span className="ml-0.5 text-rose-500">*</span>
        <span className="mt-0.5 block text-xs font-normal text-slate-600">
          {isAll ? '모든 직원이 봅니다' : '고른 공간에 들어가 있는 사람이 봅니다'}
        </span>
      </p>
      <div className="flex flex-wrap gap-2">
        {isSuperAdmin && (
          <ScopeCheckbox
            checked={isAll}
            label="모든 직원"
            onChange={() =>
              onChange({
                visibilityType: isAll ? SCHEDULE_VISIBILITY.SPACE : SCHEDULE_VISIBILITY.ALL,
                scopeKeys: [],
              })
            }
          />
        )}
        {publishableSpaces(spaces, currentKeys).map((space) => (
          <ScopeCheckbox
            key={space.scopeKey}
            checked={!isAll && scopeKeys.includes(space.scopeKey)}
            label={space.name}
            onChange={() => toggleSpace(space.scopeKey)}
          />
        ))}
      </div>
      {error && <p className="text-xs text-rose-600">{error}</p>}
    </div>
  )
}
