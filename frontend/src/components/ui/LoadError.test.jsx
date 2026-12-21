import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'
import { isMissing, loadErrorOf } from '@/shared/lib/loadError'

const buttons = vi.hoisted(() => [])
vi.mock('./Button', async (importOriginal) => {
  const Button = (await importOriginal()).default
  return {
    default: (props) => {
      buttons.push(props)
      return <Button {...props} />
    },
  }
})

import LoadError from './LoadError'

const render = (element) => renderToStaticMarkup(<MemoryRouter>{element}</MemoryRouter>)
const SERVER_DOWN = { status: 500, code: 'INTERNAL_ERROR', message: '서버 처리 중 문제가 발생했습니다.' }

describe('불러오지 못했을 때의 안내', () => {
  it('한 문장으로 알리고 다시 시도할 수 있게 한다', () => {
    const html = render(<LoadError error={SERVER_DOWN} onRetry={() => {}} />)
    expect(html).toContain('목록을 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
    expect(html).toContain('role="alert"')
  })

  it('「다시 시도」를 누르면 다시 불러온다', () => {
    const onRetry = vi.fn(async () => {})
    buttons.length = 0
    render(<LoadError error={SERVER_DOWN} onRetry={onRetry} />)
    buttons.find((props) => props.onClick).onClick()
    expect(onRetry).toHaveBeenCalledOnce()
  })

  it('없거나 볼 수 없는 것은 다시 해도 같으므로 그 까닭만 알리고 목록으로 돌아가게 한다', () => {
    for (const status of [403, 404]) {
      const html = render(
        <LoadError
          error={{ status }}
          onRetry={() => {}}
          title="자료를 불러오지 못했습니다."
          missingTitle="없거나 볼 수 없는 자료입니다."
          backTo="/admin/documents/source"
          backLabel="원본 문서 목록으로"
        />,
      )
      expect(html).toContain('없거나 볼 수 없는 자료입니다.')
      expect(html).not.toContain('다시 시도')
      expect(html).toContain('href="/admin/documents/source"')
      expect(html).toContain('원본 문서 목록으로')
    }
  })

  it('서버나 연결 문제면 다시 시도와 목록으로 가는 길을 함께 준다', () => {
    const html = render(
      <LoadError
        error={{ status: 0, code: 'NETWORK_ERROR' }}
        onRetry={() => {}}
        title="자료를 불러오지 못했습니다."
        missingTitle="없거나 볼 수 없는 자료입니다."
        backTo="/admin/documents/source"
      />,
    )
    expect(html).toContain('자료를 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
    expect(html).toContain('href="/admin/documents/source"')
  })

  it('좁은 자리에는 한 줄로 낸다', () => {
    const html = render(<LoadError compact error={SERVER_DOWN} onRetry={() => {}} title="버전 기록을 불러오지 못했습니다." />)
    expect(html).toMatch(/^<span role="alert"/)
    expect(html).toContain('버전 기록을 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
  })
})

describe('불러오지 못한 것 가리기', () => {
  it('403·404 는 없거나 볼 수 없는 것이다', () => {
    expect(isMissing({ status: 403 })).toBe(true)
    expect(isMissing({ status: 404 })).toBe(true)
    expect(isMissing({ status: 500 })).toBe(false)
    expect(isMissing(null)).toBe(false)
  })

  it('보여 줄 자료가 없을 때만 실패로 본다. 받아 둔 것이 있으면 그것을 계속 보인다', () => {
    expect(loadErrorOf({ isError: true, error: SERVER_DOWN, data: undefined })).toBe(SERVER_DOWN)
    expect(loadErrorOf({ isError: true, error: SERVER_DOWN, data: { items: [] } })).toBeNull()
    expect(loadErrorOf({ isError: false, error: null, data: undefined })).toBeNull()
  })
})
