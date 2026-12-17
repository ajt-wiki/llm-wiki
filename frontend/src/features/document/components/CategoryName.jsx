/** 표의 카테고리. 이름이 길면 줄여서 파일 이름의 자리를 지킨다. */
export default function CategoryName({ name }) {
  if (!name) return <span className="text-slate-500">없음</span>
  return (
    <span className="block max-w-32 truncate" title={name}>
      {name}
    </span>
  )
}
