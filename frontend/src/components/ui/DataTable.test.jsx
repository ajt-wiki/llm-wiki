import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it, vi } from 'vitest'
import DataTable from './DataTable'
import EmptyState from './EmptyState'
import { pressRow } from './pressRow'

// 열 너비 고정(table-fixed)은 상단 카드 필터로 행이 바뀌어도 열 위치가 그대로여야 한다는
// 요구에서 나왔다 — 행 내용이 달라도 같은 colgroup 이 나오는지가 핵심이다.
const COLUMNS = [
  { key: 'name', header: '이름', width: '30%' },
  { key: 'email', header: '이메일', width: '70%' },
]

describe('DataTable 열 너비', () => {
  it('width 를 준 열이 있으면 table-fixed 와 colgroup 으로 그린다', () => {
    const html = renderToStaticMarkup(
      <DataTable columns={COLUMNS} rows={[{ name: '홍길동', email: 'a@ajt.com' }]} rowKey="email" />,
    )
    expect(html).toContain('table-fixed')
    expect(html).toContain('<colgroup>')
    expect(html).toContain('width:30%')
    expect(html).toContain('width:70%')
  })

  it('행 내용이 달라도 열 너비는 같다', () => {
    const render = (rows) =>
      renderToStaticMarkup(<DataTable columns={COLUMNS} rows={rows} rowKey="email" />)
    const short = render([{ name: '김', email: 'a@ajt.com' }])
    const long = render([{ name: '김민수', email: 'very.long.address@ajt.co.kr' }])
    const colgroupOf = (html) => html.slice(html.indexOf('<colgroup>'), html.indexOf('</colgroup>'))
    expect(colgroupOf(short)).toBe(colgroupOf(long))
  })

  it('문자열 값은 줄바꿈 대신 한 줄로 줄이고 전체 값을 title 로 남긴다', () => {
    const longName = '강인사'.padEnd(40, '○')
    const html = renderToStaticMarkup(
      <DataTable columns={COLUMNS} rows={[{ name: longName, email: 'a@ajt.com' }]} rowKey="email" />,
    )
    expect(html).toContain('truncate')
    expect(html).toContain(`title="${longName}"`)
  })

  it('배지·버튼 같은 노드 값에는 줄임을 걸지 않는다', () => {
    const html = renderToStaticMarkup(
      <DataTable
        columns={[{ key: 'status', header: '상태', width: '100%', render: () => <span>활성</span> }]}
        rows={[{ status: 'active' }]}
        rowKey="status"
      />,
    )
    expect(html).not.toContain('truncate')
    expect(html).not.toContain('title=')
  })

  it('width 가 없으면 기존처럼 내용에 맞춰 그린다', () => {
    const html = renderToStaticMarkup(
      <DataTable columns={[{ key: 'name', header: '이름' }]} rows={[]} rowKey="name" />,
    )
    expect(html).not.toContain('table-fixed')
    expect(html).not.toContain('<colgroup>')
  })

  it('표는 왼쪽으로 맞춰 위아래로 훑어볼 수 있게 한다', () => {
    const html = renderToStaticMarkup(
      <DataTable
        columns={[
          { key: 'name', header: '이름' },
          { key: 'status', header: '상태', render: () => <span>활성</span> },
        ]}
        rows={[{ name: '김민수', status: 'active' }]}
        rowKey="name"
      />,
    )
    expect(html).not.toContain('text-center')
    expect(html).not.toContain('justify-center')
  })

  it('열 너비를 고정한 표는 좁은 화면에서 찌그러지지 않고 옆으로 밀린다', () => {
    const html = renderToStaticMarkup(
      <DataTable
        columns={[{ key: 'name', header: '이름', width: '50%' }]}
        rows={[{ name: '김민수' }]}
        rowKey="name"
      />,
    )
    expect(html).toMatch(/<table class="[^"]*min-w-/)
  })
})

describe('DataTable 묶음', () => {
  const columns = [
    { key: 'day', header: '올린 날', group: true, render: (row, count) => `${row.day} ${count}개` },
    { key: 'name', header: '파일' },
  ]
  const rows = [
    { id: 1, day: '4일', name: '가' },
    { id: 2, day: '4일', name: '나' },
    { id: 3, day: '5일', name: '다' },
  ]
  const html = renderToStaticMarkup(<DataTable columns={columns} rows={rows} groupBy={(row) => row.day} />)

  it('묶음 칸은 묶음마다 한 번만 나오고 그 줄들에 걸친다', () => {
    expect(html.match(/4일 2개/g)).toHaveLength(1)
    expect(html).toMatch(/<td[^>]*rowSpan="2"[^>]*>4일 2개/)
    expect(html).toMatch(/<td[^>]*rowSpan="1"[^>]*>5일 1개/)
  })

  it('파일은 모두 나온다', () => {
    for (const name of ['가', '나', '다']) expect(html).toContain(`>${name}</`)
  })
})

describe('DataTable 불러오지 못했을 때', () => {
  const columns = [{ key: 'name', header: '이름' }]
  const failure = { status: 500, code: 'INTERNAL_ERROR', message: '서버 처리 중 문제가 발생했습니다.' }
  const empty = <EmptyState title="조건에 맞는 직원이 없습니다" />

  it('목록을 불러오지 못했으면 비었다고 하지 않고 다시 시도하게 한다', () => {
    const html = renderToStaticMarkup(
      <DataTable columns={columns} rows={[]} error={failure} onRetry={() => {}} emptyState={empty} />,
    )
    expect(html).toContain('목록을 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
    expect(html).not.toContain('조건에 맞는 직원이 없습니다')
  })

  it('정말 비었을 때만 비었다고 한다', () => {
    const html = renderToStaticMarkup(<DataTable columns={columns} rows={[]} emptyState={empty} />)
    expect(html).toContain('조건에 맞는 직원이 없습니다')
    expect(html).not.toContain('불러오지 못했습니다')
  })

  it('이미 받은 줄이 있으면 다시 받다 실패해도 그 줄을 계속 보인다', () => {
    const html = renderToStaticMarkup(
      <DataTable columns={columns} rows={[{ id: 1, name: '김민수' }]} error={failure} onRetry={() => {}} />,
    )
    expect(html).toContain('김민수')
    expect(html).not.toContain('불러오지 못했습니다')
  })
})

describe('줄 전체를 눌러 열기', () => {
  // 줄 안의 무엇을 눌렀는지만 흉내 낸다. interactive 는 링크나 단추, link 는 그 줄이 여는 것이다.
  const press = ({ interactive = null, link = { dispatchEvent: vi.fn() }, selected = '', inside = true, ...keys } = {}) => {
    pressRow(
      {
        target: { closest: () => interactive },
        currentTarget: { contains: () => inside, querySelector: () => link },
        ...keys,
      },
      { getSelection: () => selected, createClick: (options) => options },
    )
    return link.dispatchEvent
  }

  it('빈 곳을 눌러도 이름을 누른 것과 같이 연다', () => {
    expect(press()).toHaveBeenCalledOnce()
  })

  it('새 탭으로 열려고 함께 누른 키를 그대로 넘긴다', () => {
    expect(press({ metaKey: true })).toHaveBeenCalledWith(expect.objectContaining({ metaKey: true }))
  })

  it('줄 안의 다른 링크나 단추를 누르면 그것만 한다', () => {
    expect(press({ interactive: {} })).not.toHaveBeenCalled()
  })

  it('줄에서 띄운 창 안을 누른 것은 줄을 누른 것으로 치지 않는다', () => {
    expect(press({ inside: false })).not.toHaveBeenCalled()
  })

  it('글자를 끌어 고르는 중이면 열지 않는다', () => {
    expect(press({ selected: 'a@ajt.com' })).not.toHaveBeenCalled()
  })
})

describe('DataTable 좁은 화면', () => {
  const columns = [
    { key: 'name', header: '공간' },
    { key: 'role', header: '내 역할' },
    { key: 'actions', header: '', render: () => <button type="button">들어가기 요청</button> },
  ]
  const render = () =>
    renderToStaticMarkup(
      <DataTable columns={columns} rows={[{ name: '인사 규정', role: '구성원' }]} rowKey="name" tableClassName="sm:min-w-[640px]" stackOnNarrow />,
    )
  // 첫 칸 안의 좁은 화면용 묶음.
  const narrowBlock = (html) => html.match(/<td[^>]*>(.*?)<\/td>/)[1].match(/<div class="[^"]*sm:hidden[^"]*">(.*)<\/div>/)?.[1] ?? ''

  it('stackOnNarrow 면 좁은 화면에서 머리글 있는 열을 숨기고 첫 칸 아래에 머리글을 붙여 쌓는다', () => {
    const html = render()
    const block = narrowBlock(html)
    expect(block).toContain('내 역할')
    expect(block).toContain('구성원')
    // 숨기는 열은 머리글과 칸 모두 좁은 화면에서만 숨긴다.
    expect(html.match(/<th[^>]*max-sm:hidden/g)).toHaveLength(1)
    expect(html.match(/<td[^>]*max-sm:hidden/g)).toHaveLength(1)
    // 머리글 없는 단추 열은 숨기지 않아 옆으로 밀지 않아도 보이고, 두 번 그리지도 않는다.
    expect(block).not.toContain('들어가기 요청')
    expect(html.match(/>들어가기 요청</g)).toHaveLength(1)
  })

  it('주지 않으면 좁은 화면용 묶음을 그리지 않는다', () => {
    const html = renderToStaticMarkup(<DataTable columns={columns} rows={[{ name: '인사 규정', role: '구성원' }]} rowKey="name" />)
    expect(html).not.toContain('max-sm:hidden')
    expect(html).not.toContain('sm:hidden')
  })
})

describe('DataTable 좁은 화면의 줄 제목', () => {
  // 첫 열이 날짜처럼 줄을 알아보기 어려운 값이면 narrowTitle 을 준 열을 줄 제목으로 남긴다.
  const columns = [
    { key: 'day', header: '언제' },
    { key: 'action', header: '한 일', narrowTitle: true, className: 'truncate' },
    { key: 'who', header: '누가' },
  ]
  const html = renderToStaticMarkup(
    <DataTable columns={columns} rows={[{ day: '4일', action: '자료 승인', who: '김민수' }]} rowKey="day" stackOnNarrow />,
  )
  const cells = html.match(/<td[^>]*>.*?<\/td>/g)

  it('narrowTitle 열은 숨기지 않고 그 아래에 나머지 열을 쌓는다', () => {
    expect(cells[1]).not.toContain('max-sm:hidden')
    expect(cells[1]).toMatch(/sm:hidden.*언제.*4일.*누가.*김민수/)
    // 첫 열은 다른 열처럼 좁은 화면에서 숨긴다.
    expect(cells[0]).toContain('max-sm:hidden')
    expect(html.match(/<th[^>]*max-sm:hidden/g)).toHaveLength(2)
  })

  it('줄 제목 칸은 좁은 화면에서 줄을 바꿔 화면 밖으로 밀지 않는다', () => {
    expect(cells[1]).toMatch(/class="[^"]*max-sm:whitespace-normal/)
  })
})

describe('DataTable 좁은 화면의 묶음', () => {
  const columns = [
    { key: 'day', header: '올린 날', group: true, render: (row, count) => `${row.day} ${count}개` },
    { key: 'name', header: '파일', narrowTitle: true },
    { key: 'state', header: '상태' },
  ]
  const rows = [
    { id: 1, day: '4일', name: '가', state: '승인 대기' },
    { id: 2, day: '4일', name: '나', state: '반려됨' },
  ]
  const html = renderToStaticMarkup(<DataTable columns={columns} rows={rows} groupBy={(row) => row.day} stackOnNarrow />)

  it('묶음 칸은 묶음의 첫 줄 아래에만 한 번 쌓고, 상태는 줄마다 쌓는다', () => {
    // 넓은 화면의 묶음 칸 한 번, 좁은 화면의 첫 줄 아래 한 번.
    expect(html.match(/4일 2개/g)).toHaveLength(2)
    expect(html.match(/승인 대기/g)).toHaveLength(2)
    expect(html.match(/반려됨/g)).toHaveLength(2)
    expect(html).toMatch(/<td[^>]*rowSpan="2"[^>]*max-sm:hidden/)
  })
})
