import { Link } from 'react-router-dom'
import { cn } from '@/shared/lib/cn'
import { fileSizeLabel, splitFileName } from '@/shared/lib/fileLabel'

/** 파일 형식 배지. 이름에서 뺀 확장자를 대신 보여 준다. */
export function FileTypeMark({ extension, className }) {
  return (
    <span
      aria-hidden="true"
      className={cn(
        'grid h-[22px] w-[38px] shrink-0 place-items-center rounded border border-slate-300 bg-white text-[0.6875rem] font-bold text-slate-600',
        className,
      )}
    >
      {extension.slice(0, 4) || '파일'}
    </span>
  )
}

/** 자료 목록의 첫 칸: 형식, 이름, 크기와 버전. `to` 가 있으면 이름을 눌러 연다. */
export default function FileCell({ document, to }) {
  const { name, extension } = splitFileName(document.originalFileName)
  const nameClass = 'block truncate font-semibold text-slate-900'
  return (
    <div className="flex min-w-0 items-center gap-2.5">
      <FileTypeMark extension={extension} />
      <div className="min-w-0">
        {to ? (
          <Link
            to={to}
            title={document.originalFileName}
            className={cn(nameClass, 'focus-ring rounded-sm hover:text-primary-700 hover:underline')}
          >
            {name}
          </Link>
        ) : (
          <span className={nameClass} title={document.originalFileName}>
            {name}
          </span>
        )}
        <span className="block text-xs text-slate-500">
          {fileSizeLabel(document.fileSize)}
          {document.versionNo > 1 && `, ${document.versionNo}번째 버전`}
        </span>
      </div>
    </div>
  )
}
