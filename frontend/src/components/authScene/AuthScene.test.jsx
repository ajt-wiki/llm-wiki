import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import AuthScene from './AuthScene'
import CalendarStory from './CalendarStory'
import WikiStory from './WikiStory'

const valuesOf = (html, name) => [...html.matchAll(new RegExp(`data-${name}="([^"]+)"`, 'g'))].map((match) => match[1])

describe('로그인 화면 그림', () => {
  it.each([
    ['위키의 문장', WikiStory],
    ['달력의 일정', CalendarStory],
  ])('%s은 모두 흩어진 파일 가운데 하나에서 나오고, 쓰이지 않는 파일은 없다', (_, Story) => {
    const html = renderToStaticMarkup(<Story />)
    const files = valuesOf(html, 'source')
    const cited = valuesOf(html, 'cites')
    expect(files.length).toBeGreaterThan(1)
    expect([...new Set(cited)].sort()).toEqual(files)
  })

  it('달력의 일정은 주말에 걸치지 않는다', () => {
    const columns = valuesOf(renderToStaticMarkup(<CalendarStory />), 'columns').map((value) => value.split('-').map(Number))
    expect(columns.length).toBeGreaterThan(0)
    columns.forEach(([from, to]) => {
      expect(from).toBeGreaterThanOrEqual(1)
      expect(to).toBeLessThanOrEqual(5)
    })
  })

  it('위키 장면부터 보여 주고, 그림은 화면 낭독기가 한 문장으로 읽는다', () => {
    const html = renderToStaticMarkup(<AuthScene />)
    expect(html).toContain('위키 하나로 정리합니다')
    expect(html).not.toContain('달력 하나로 모읍니다')
    expect(html).toMatch(/sr-only">[^<]*위키[^<]*달력/)
  })

  it('계속 움직이는 그림이라 멈추는 단추를 둔다', () => {
    expect(renderToStaticMarkup(<AuthScene />)).toContain('aria-label="그림 멈추기"')
  })
})
