import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import { scrollsOnPhone, visibleOnPhone } from '@/components/ui/narrowTable.testUtil'
import { SCHEDULE_VISIBILITY } from '@/shared/constants/enums'
import ScheduleDraftTable from './ScheduleDraftTable'

const year = new Date().getFullYear()
const draft = {
  id: '7',
  title: '소방 점검',
  start: new Date(year, 11, 18, 14, 0),
  end: new Date(year, 11, 18, 15, 0),
  location: null,
  visibilityType: SCHEDULE_VISIBILITY.SPACE,
  scopeKeys: ['S-hr'],
}
const render = (changes) =>
  renderToStaticMarkup(
    <ScheduleDraftTable
      drafts={[{ ...draft, ...changes }]}
      spaces={[{ scopeKey: 'S-hr', name: '인사 규정' }]}
      onOpen={() => {}}
    />,
  )

describe('ScheduleDraftTable', () => {
  it('승인하기 전에 볼 것을 한 줄에 적는다', () => {
    const html = render()
    expect(html).toContain('소방 점검')
    expect(html).toContain('12월 18일 14:00~15:00')
    expect(html).toContain('인사 규정')
    expect(html).toContain('미정')
    expect(html).toContain('확인하기')
  })

  it('어느 파일에서 찾았는지 알면 함께 적는다', () => {
    expect(render()).not.toContain('undefined')
    expect(render({ raw: { sourceDocument: { originalFileName: '연말_행사.csv' } } })).toContain('연말_행사.csv')
  })

  it('휴대폰에서는 옆으로 밀지 않아도 언제·누구에게와 확인 단추가 보인다', () => {
    const html = render()
    expect(scrollsOnPhone(html)).toBe(false)
    const phone = visibleOnPhone(html)
    for (const text of ['소방 점검', '12월 18일 14:00~15:00', '인사 규정', '확인하기']) expect(phone).toContain(text)
  })
})
