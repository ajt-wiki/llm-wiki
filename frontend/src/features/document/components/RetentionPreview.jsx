import { formatBytes } from '@/shared/lib/formatBytes'

// 저장하면 지워질 양. 지운 파일은 되살릴 수 없어서 저장하기 전에 보여 준다.
export default function RetentionPreview({ preview, isError }) {
  if (isError) {
    return <p className="text-sm font-medium text-rose-600">지울 양을 계산하지 못했습니다. 화면을 새로 고친 뒤 다시 시도해주세요.</p>
  }
  if (!preview) return <p className="text-sm text-slate-400">지울 양을 계산하고 있습니다.</p>
  if (preview.count === 0) return <p className="text-sm text-slate-500">지금 지울 파일은 없습니다. 앞으로 개수를 넘으면 하루에 한 번 지웁니다.</p>
  return (
    <p className="text-sm font-medium text-amber-700">
      {`하루 안에 옛 파일 ${preview.count}개(${formatBytes(preview.bytes)})를 지웁니다.`}
    </p>
  )
}
