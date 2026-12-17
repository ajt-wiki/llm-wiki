import { useRef, useState } from 'react'
import { Upload } from 'lucide-react'
import { cn } from '@/shared/lib/cn'

/** 파일을 끌어다 놓거나 눌러서 고르는 칸. 고른 파일은 그대로 onFiles 로 넘긴다. */
export default function DropArea({
  accept,
  hint,
  disabled = false,
  multiple = true,
  onFiles,
  className,
  children = '파일을 끌어다 놓거나 눌러서 고르기',
}) {
  const inputRef = useRef(null)
  const [over, setOver] = useState(false)
  return (
    <>
      <button
        type="button"
        disabled={disabled}
        onClick={() => inputRef.current?.click()}
        onDragOver={(event) => {
          event.preventDefault()
          setOver(true)
        }}
        onDragLeave={() => setOver(false)}
        onDrop={(event) => {
          event.preventDefault()
          setOver(false)
          if (!disabled) onFiles(event.dataTransfer.files)
        }}
        className={cn(
          'focus-ring flex w-full flex-col items-center justify-center gap-1 rounded-lg border border-dashed px-4 py-6 text-center transition-colors disabled:cursor-not-allowed disabled:opacity-60',
          over ? 'border-primary-600 bg-primary-50' : 'border-slate-300 bg-white hover:border-primary-400 hover:bg-primary-50/50',
          className,
        )}
      >
        <Upload className="mb-1 size-5 text-primary-600" />
        <span className="text-sm font-semibold text-slate-900">{children}</span>
        {hint && <span className="text-xs text-slate-500">{hint}</span>}
      </button>
      <input
        ref={inputRef}
        type="file"
        multiple={multiple}
        hidden
        accept={accept.map((extension) => `.${extension}`).join(',')}
        onChange={(event) => {
          onFiles(event.target.files)
          event.target.value = ''
        }}
      />
    </>
  )
}
