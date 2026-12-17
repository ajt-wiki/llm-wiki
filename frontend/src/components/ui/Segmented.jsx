import { cn } from '@/shared/lib/cn'

/** 둘셋 가운데 하나를 고르는 나란한 단추. options=[{ value, label }] */
export default function Segmented({ label, options, value, onChange, disabled = false, className }) {
  return (
    <div
      role="group"
      aria-label={label}
      className={cn('inline-flex h-8 rounded-lg border border-slate-300 bg-white p-0.5', disabled && 'opacity-60', className)}
    >
      {options.map((option) => (
        <button
          key={option.value}
          type="button"
          disabled={disabled}
          aria-pressed={option.value === value}
          onClick={() => onChange(option.value)}
          className={cn(
            'focus-ring h-full rounded-md px-3 text-sm disabled:cursor-not-allowed',
            option.value === value ? 'bg-primary-100 font-bold text-primary-800' : 'text-slate-600 hover:text-slate-900',
          )}
        >
          {option.label}
        </button>
      ))}
    </div>
  )
}
