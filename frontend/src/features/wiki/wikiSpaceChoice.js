// 위키 화면을 처음 열 때 보여 줄 공간. 지난번에 보던 공간을 열고, 없거나 비었으면 위키가 있는 첫 공간을 연다.
// 공간 목록의 맨 앞(전체 공개)이 비어 있는 회사가 많다 — 그대로 열면 「위키가 없다」만 보고 돌아간다.

const LAST_SPACE_KEY = 'wiki-last-space'

const hasPages = (space) => (space?.wikiCount ?? 0) > 0

export function chooseSpace(spaces, remembered) {
  const last = spaces.find((space) => space.scopeKey === remembered)
  if (hasPages(last)) return last.scopeKey
  return (spaces.find(hasPages) ?? last ?? spaces[0])?.scopeKey ?? ''
}

// 공간 키만 남긴다. 다른 계정으로 바꿔도 그 사람이 볼 수 없는 공간이면 chooseSpace 가 건너뛴다.
export function readLastSpace() {
  try {
    return globalThis.localStorage?.getItem(LAST_SPACE_KEY) ?? null
  } catch {
    // 사파리 프라이빗 모드 등에서 localStorage 접근 자체가 던진다.
    return null
  }
}

export function rememberSpace(scopeKey) {
  try {
    globalThis.localStorage?.setItem(LAST_SPACE_KEY, scopeKey)
  } catch {
    // 기억하지 못해도 다음에 위키가 있는 첫 공간을 연다.
  }
}
