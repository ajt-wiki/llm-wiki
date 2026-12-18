/**
 * 쓰던 글이 있는데 다른 화면으로 가려는지. 저장하고 넘어갈 때는 `navigate(주소, { state: { saved: true } })` 로
 * 알린다. 로그인이 끝나 로그인 화면으로 가는 것은 막아도 소용이 없으므로 그대로 보낸다.
 */
export const blocksLeaving = ({ dirty, current, next }) =>
  dirty && current.pathname !== next.pathname && !next.state?.saved && next.pathname !== '/login'
