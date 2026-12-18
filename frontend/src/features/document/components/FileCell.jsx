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

/**
 * 자료 목록의 첫 칸: 형식, 이름, 크기와 버전. `to` 가 있으면 이름을 눌러 그 화면을, `onOpen` 이 있으면 창을 연다.
 * 크기 대신 적을 것이 있으면 `detail` 로 준다.
 * `inline` 이면 형식과 버전을 이름 옆에 작게 적어 한 줄로 만든다. 여러 줄을 훑는 목록에 쓴다.
 */
export default function FileCell({ document, to, onOpen, detail, inline = false }) {
  const { name, extension } = splitFileName(document.originalFileName)
  const nameClass = 'block max-w-full truncate font-semibold text-slate-900'
  const openClass = cn(nameClass, 'focus-ring rounded-sm text-left hover:text-primary-700 hover:underline')
  return (
    <div className={cn('flex min-w-0', inline ? 'items-baseline gap-2' : 'items-center gap-2.5')}>
      {!inline && <FileTypeMark extension={extension} />}
      <div className="min-w-0">
        {to ? (
          <Link
            to={to}
            data-row-link
            title={document.originalFileName}
            className={openClass}
          >
            {name}
          </Link>
        ) : onOpen ? (
          <button
            type="button"
            data-row-link
            onClick={onOpen}
            title={document.originalFileName}
            className={openClass}
          >
            {name}
          </button>
        ) : (
          <span className={nameClass} title={document.originalFileName}>
            {name}
          </span>
        )}
        {!inline && (
          <span className="block truncate text-xs text-slate-600">
            {detail ?? (
              <>
                {fileSizeLabel(document.fileSize)}
                {document.versionNo > 1 && `, ${document.versionNo}번째 버전`}
              </>
            )}
          </span>
        )}
      </div>
      {inline && (
        <span className="shrink-0 text-xs text-slate-500">
          {extension}
          {document.versionNo > 1 && `, ${document.versionNo}번째 버전`}
        </span>
      )}
    </div>
  )
}
