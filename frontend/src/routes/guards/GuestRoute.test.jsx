// 로그인하면 user가 바뀌는 순간 GuestRoute가 먼저 화면을 옮긴다. 여기서 홈으로 보내면 로그인 화면이 기억해 둔 곳은 쓰이지 않는다.
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const auth = vi.hoisted(() => ({ value: {} }))
vi.mock('@/hooks/useAuth', () => ({ useAuth: () => auth.value }))
vi.mock('react-router-dom', async (importOriginal) => ({
  ...(await importOriginal()),
  Navigate: ({ to }) => <i>{to}</i>,
}))

import GuestRoute from './GuestRoute'

const target = (entry) =>
  renderToStaticMarkup(<MemoryRouter initialEntries={[entry]}><GuestRoute /></MemoryRouter>).replace(/<\/?i>/g, '')

describe('로그인하면 가려던 곳으로 보낸다', () => {
  beforeEach(() => { auth.value = { isAuthenticated: true, initializing: false } })

  it('로그인 화면에 오기 전에 가려던 곳이 있으면 그곳으로 간다', () => {
    const from = { pathname: '/search', search: '?q=연차', hash: '' }
    expect(target({ pathname: '/login', state: { from } })).toBe('/search?q=연차')
  })

  it('없으면 홈으로 간다', () => {
    expect(target('/login')).toBe('/')
  })
})
