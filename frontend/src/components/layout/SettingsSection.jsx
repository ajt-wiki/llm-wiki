import { cn } from '@/shared/lib/cn'

/** 설정 화면의 한 묶음. 왼쪽에 무엇인지 적고 오른쪽에서 고친다. 묶음 사이는 선으로만 나눈다. */
export default function SettingsSection({ title, description, className, children }) {
  return (
    <section
      className={cn(
        'grid gap-x-10 gap-y-4 border-b border-slate-200 py-7 first:pt-1 last:border-b-0 md:grid-cols-[14rem_minmax(0,36rem)]',
        className,
      )}
    >
      <div>
        <h2 className="text-[0.9375rem] font-bold text-slate-900">{title}</h2>
        {description && <p className="mt-1 text-sm leading-6 break-keep text-slate-600">{description}</p>}
      </div>
      <div className="min-w-0">{children}</div>
    </section>
  )
}
