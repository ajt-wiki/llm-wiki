import { Upload } from 'lucide-react'
import { Button, EmptyState } from '@/components/ui'

// 고른 공간에 위키가 없을 때. 자료를 올릴 길과, 위키가 있는 다른 공간을 함께 보여 준다.
export default function WikiSpaceEmpty({ spaces, scopeKey, onPickSpace, onUpload }) {
  const others = spaces.filter((space) => space.scopeKey !== scopeKey && (space.wikiCount ?? 0) > 0)

  return (
    <EmptyState
      title="이 공간에는 아직 위키가 없습니다"
      description="자료를 올리면 AI가 읽고 위키로 정리합니다."
      action={
        <div className="flex flex-col items-center gap-5">
          <Button variant="primary" size="sm" onClick={onUpload}>
            <Upload className="size-4" />
            자료 올리기
          </Button>
          {others.length > 0 && (
            <div className="text-sm text-slate-600">
              <p>위키가 있는 공간</p>
              <ul className="mt-2 flex flex-wrap justify-center gap-2">
                {others.map((space) => (
                  <li key={space.scopeKey}>
                    <button
                      type="button"
                      onClick={() => onPickSpace(space.scopeKey)}
                      className="focus-ring rounded-lg border border-slate-300 bg-white px-3 py-1.5 font-semibold text-slate-900 transition-colors hover:border-primary-400 hover:bg-primary-50"
                    >
                      {space.name} <span className="font-normal text-slate-500">{space.wikiCount}개</span>
                    </button>
                  </li>
                ))}
              </ul>
            </div>
          )}
        </div>
      }
    />
  )
}
