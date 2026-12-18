import { ALL_SCOPE_KEY } from '@/shared/constants/enums'

// 공간 이름 앞에 붙는 색인 탭의 색. 공간에는 색을 정하는 곳이 없어 키로 고른다 —
// 같은 공간은 누가 어느 화면에서 봐도 같은 색이다. 색만으로 구분하지 않게 이름을 늘 함께 적는다.
const ALL_SPACE = '#17694c'
const PALETTE = ['#3b6fb5', '#d9822b', '#8a4f9e', '#b3475f', '#2b8a94', '#6b6f3a', '#9a5b34', '#5a63c4']

export function spaceColor(scopeKey) {
  if (scopeKey === ALL_SCOPE_KEY) return ALL_SPACE
  let hash = 0
  for (const char of String(scopeKey ?? '')) hash = (hash * 31 + char.codePointAt(0)) >>> 0
  return PALETTE[hash % PALETTE.length]
}
