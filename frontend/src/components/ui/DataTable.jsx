import { cn } from '@/shared/lib/cn'
import { pressRow } from './pressRow'
import Spinner from './Spinner'
import EmptyState from './EmptyState'
import LoadError from './LoadError'

// 설정형 테이블.
// columns: [{ key, header, render?(row), className?, headerClassName?, width? }]
//
// width('20%' 같은 CSS 값)를 하나라도 주면 `table-fixed` + <colgroup> 으로 열 너비를 **고정**한다.
// 기본값(table-auto)은 지금 보이는 행의 내용으로 너비를 정하기 때문에, 상단 카드로 필터를
// 바꿀 때마다(전체 직원 → 관리자) 같은 표인데 열 위치가 통째로 밀린다 — 화면이 바뀐 것처럼 보인다.
// 대신 좁은 화면에서는 열이 함께 눌려 이름이 한 글자만 남으므로, 최소 너비를 두고 옆으로 밀게 한다.
// rows: 데이터 배열, rowKey: 행 고유키(문자열 키 또는 (row)=>key)
// toolbar: 상단 도구영역(검색/필터/버튼)
// error, onRetry: 목록을 불러오지 못했을 때의 오류와 다시 불러오는 함수(query.refetch). 비었다는 안내 대신
// 불러오지 못했다고 알리고 다시 시도하게 한다. 이미 받은 줄이 있으면 다시 받다 실패해도 그 줄을 계속 보인다.
// groupBy: (row)=>묶음 키. 같은 키가 이어지는 줄을 한 묶음으로 보고, group: true 인 열을 묶음마다
// 한 번만 그린다. 그 열의 render 는 (묶음의 첫 줄, 묶음의 줄 수)를 받는다.
// stackOnNarrow: 좁은 화면(sm 미만)에서 머리글이 있는 둘째 열부터는 숨기고 첫 칸 아래에 「머리글 값」으로 쌓는다.
// 옆으로 밀어야 보이던 상태가 한눈에 보인다. 머리글이 없는 열(단추)은 그대로 오른쪽에 남겨 늘 보이게 한다.
// 이때 표의 최소 너비는 sm 이상에서만 주어야 한다(tableClassName="sm:min-w-[…]").
// 첫 열이 날짜처럼 줄을 알아보기 어려운 값이면 줄 제목으로 남길 열에 narrowTitle: true 를 준다.
// 묶음 칸(group)은 좁은 화면에서 묶음의 첫 줄 아래에만 한 번 쌓는다.
// 줄 전체를 눌러 열게 하려면 render 안의 링크나 단추에 data-row-link 를 단다(FileCell 은 이미 달려 있다).
export default function DataTable({
  columns,
  rows,
  rowKey = 'id',
  loading = false,
  emptyState,
  error,
  onRetry,
  toolbar,
  className,
  tableClassName,
  // 스크롤 영역에 붙일 클래스. 높이를 제한해 표 안에서만 스크롤하게 할 때 쓴다
  // (예: 'max-h-[28rem]'). overflow-x-auto 는 세로도 함께 auto 가 되므로 이 div 가
  // 스크롤 컨테이너다 — 바깥에 높이를 걸면 헤더까지 같이 밀려 올라간다.
  scrollClassName,
  // 헤더를 스크롤 위에 고정한다. 높이를 제한할 때 함께 쓴다.
  stickyHeader = false,
  groupBy,
  stackOnNarrow = false,
}) {
  const keyOf = (row, i) => (typeof rowKey === 'function' ? rowKey(row) : (row[rowKey] ?? i))
  // 빈 표에는 최소 너비를 주지 않는다. 좁은 화면에서 안내 글이 화면 밖으로 밀린다.
  const fixedLayout = columns.some((col) => col.width)
  const groupSizes = groupBy ? groupSizesOf(rows, groupBy) : null
  // 좁은 화면에서 남기는 줄 제목 열. 나머지 머리글 있는 열은 그 아래에 쌓는다.
  const titleIndex = Math.max(0, columns.findIndex((col) => col.narrowTitle))
  const stacks = (col, columnIndex) => columnIndex !== titleIndex && Boolean(col.header)
  const stacked = columns.filter(stacks)

  return (
    <div className={cn('overflow-hidden rounded-xl border border-slate-200 bg-white', className)}>
      {toolbar && (
        <div className="flex flex-wrap items-center gap-3 border-b border-slate-100 px-4 py-3">
          {toolbar}
        </div>
      )}
      <div className={cn('scroll-edges overflow-x-auto', scrollClassName)}>
        <table className={cn('w-full text-sm', fixedLayout && 'min-w-[860px] table-fixed', rows.length > 0 && tableClassName)}>
          {fixedLayout && (
            <colgroup>
              {columns.map((col) => (
                <col key={col.key} style={col.width ? { width: col.width } : undefined} />
              ))}
            </colgroup>
          )}
          <thead>
            <tr className="border-b border-slate-200 text-xs font-semibold text-slate-500">
              {columns.map((col, columnIndex) => (
                <th
                  key={col.key}
                  className={cn(
                    'whitespace-nowrap px-4 py-2.5 text-left',
                    // tr 의 배경은 sticky 로 떠오른 th 를 덮어주지 못한다 — th 에 직접 준다.
                    stickyHeader && 'sticky top-0 z-10 bg-white',
                    // 자료가 오기 전에도 같은 열이 남는 폭을 가져가야 머리글이 튀지 않는다.
                    col.className?.includes('cell-fill') && 'w-full',
                    col.className?.includes('cell-name') && 'w-72',
                    stackOnNarrow && stacks(col, columnIndex) && 'max-sm:hidden',
                    col.headerClassName,
                  )}
                >
                  {col.header}
                </th>
              ))}
            </tr>
          </thead>
          <tbody className="divide-y divide-slate-100">
            {loading ? (
              <tr>
                <td colSpan={columns.length} className="py-12">
                  <div className="flex justify-center">
                    <Spinner />
                  </div>
                </td>
              </tr>
            ) : rows.length === 0 ? (
              <tr>
                <td colSpan={columns.length} className="p-4">
                  {error ? <LoadError error={error} onRetry={onRetry} /> : (emptyState ?? <EmptyState />)}
                </td>
              </tr>
            ) : (
              rows.map((row, i) => (
                <tr
                  key={keyOf(row, i)}
                  onClick={pressRow}
                  className={cn(
                    'text-slate-700 has-[[data-row-link]]:cursor-pointer has-[[data-row-link]]:hover:bg-slate-50',
                    // 묶음의 날짜와 첫 줄이 나란히 읽히게 모든 칸을 위로 맞춘다.
                    groupSizes && 'align-top',
                    // 줄은 묶음과 묶음 사이에만 긋는다. 묶음 안까지 그으면 어디까지가 한 묶음인지 흐려진다.
                    groupSizes?.[i + 1] === 0 && 'border-b-transparent',
                  )}
                >
                  {columns.map((col, columnIndex) => {
                    if (col.group && groupSizes) {
                      if (!groupSizes[i]) return null
                      const shared = groupSizes[i] > 1
                      return (
                        // 여러 줄에 걸친 칸은 눌러도 첫 줄이 열리거나 함께 칠해지지 않게 한다.
                        <td
                          key={col.key}
                          rowSpan={groupSizes[i]}
                          onClick={shared ? (event) => event.stopPropagation() : undefined}
                          className={cn(
                            'px-4 py-3',
                            shared && 'cursor-default bg-white',
                            col.className,
                            stackOnNarrow && stacks(col, columnIndex) && 'max-sm:hidden',
                          )}
                        >
                          {col.render(row, groupSizes[i])}
                        </td>
                      )
                    }
                    const content = col.render ? col.render(row) : row[col.key]
                    // 문자열 값(이메일·부서·사번…)은 너비를 고정한 표에서 줄바꿈 대신 '…'로 줄인다.
                    // 세 줄로 늘어난 이름 한 칸 때문에 행 전체가 높아지던 문제(S15P11B106) 때문이다.
                    // 전체 값은 title 로 남겨 마우스를 올리면 볼 수 있다.
                    const plainText = typeof content === 'string' || typeof content === 'number'
                    const clamp = fixedLayout && plainText
                    return (
                    <td
                      key={col.key}
                      title={clamp ? String(content) : undefined}
                      className={cn(
                        'px-4 py-3',
                        // 좁은 화면에서 뱃지·버튼·날짜 등이 세로로 찌그러지지 않게 줄바꿈을 막는다.
                        // 표 자연 너비가 컨테이너를 넘으면 overflow-x-auto가 가로 스크롤을 만든다.
                        // 첫 열은 이름+부가정보 같은 2줄 렌더가 있어 줄바꿈을 허용한다.
                        columnIndex !== 0 && 'whitespace-nowrap',
                        // 너비를 고정한 표에서는 유난히 긴 값이 옆 열을 밀지 않고 잘린다.
                        fixedLayout && 'overflow-hidden',
                        clamp && 'truncate',
                        col.className,
                        stackOnNarrow && stacks(col, columnIndex) && 'max-sm:hidden',
                        stackOnNarrow && columnIndex === titleIndex && 'max-sm:max-w-none max-sm:min-w-0',
                        stackOnNarrow && columnIndex === titleIndex && 'max-sm:whitespace-normal',
                      )}
                    >
                      {columnIndex === titleIndex && stackOnNarrow ? (
                        <>
                          {/* 넓은 화면에서는 다른 열과 똑같이 그린다. */}
                          {columnIndex === 0 || clamp ? content : <div className="flex w-full items-center">{content}</div>}
                          <NarrowDetails columns={stacked} row={row} groupSize={groupSizes?.[i]} />
                        </>
                      ) : columnIndex === 0 || clamp ? (
                        content
                      ) : (
                        <div className="flex w-full items-center">
                          {content}
                        </div>
                      )}
                    </td>
                    )
                  })}
                </tr>
              ))
            )}
          </tbody>
        </table>
      </div>
    </div>
  )
}

// 좁은 화면에서 줄 제목 칸 아래에 쌓는 열. 빈 값은 건너뛴다.
// 묶음 칸은 묶음의 첫 줄(groupSize > 0)에만 쌓는다.
function NarrowDetails({ columns, row, groupSize }) {
  const items = columns
    .filter((col) => !col.group || groupSize == null || groupSize > 0)
    .map((col) => ({
      col,
      content: col.render ? (col.group && groupSize ? col.render(row, groupSize) : col.render(row)) : row[col.key],
    }))
    .filter(({ content }) => content != null && content !== false && content !== '')
  if (items.length === 0) return null
  return (
    <div className="mt-1.5 space-y-1 text-[0.8125rem] sm:hidden">
      {items.map(({ col, content }) => (
        <div key={col.key} className="flex flex-wrap items-baseline gap-x-2">
          <span className="shrink-0 text-slate-500">{col.header}</span>
          <div className="min-w-0">{content}</div>
        </div>
      ))}
    </div>
  )
}

// 줄마다, 그 줄에서 묶음이 시작되면 묶음의 줄 수를, 아니면 0 을 준다.
function groupSizesOf(rows, groupBy) {
  const sizes = rows.map(() => 0)
  let start = 0
  rows.forEach((row, index) => {
    if (index > 0 && groupBy(row) !== groupBy(rows[index - 1])) start = index
    sizes[start] += 1
  })
  return sizes
}
