import { cn } from '@/shared/lib/cn'

/** 여러 개를 고르는 칸 하나. 켜고 끄는 것이 보이게 네모 칸을 함께 둔다. */
export default function CheckChip({ checked, label, onChange }) {
  return (
    <label
      className={cn(
        'flex h-9 max-w-full cursor-pointer items-center gap-2 rounded-lg border px-3 text-sm font-medium',
        checked
          ? 'border-primary-600 bg-primary-50 text-primary-800'
          : 'border-slate-300 bg-white text-slate-700 hover:bg-slate-50',
      )}
    >
      <input
        type="checkbox"
        checked={checked}
        onChange={onChange}
        className="focus-ring size-4 shrink-0 rounded border-slate-300 accent-primary-600"
      />
      <span className="truncate" title={label}>
        {label}
      </span>
    </label>
  )
}
