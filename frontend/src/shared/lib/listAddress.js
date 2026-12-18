import { useSearchParams } from 'react-router-dom'

// 상세를 보고 목록으로 돌아올 때 찾던 조건이 남아 있게, 목록의 조건을 주소에 두고 기억한다.
const lastSearch = new Map()

export function rememberAddress({ pathname, search }) {
  lastSearch.set(pathname, search)
}

/** 목록으로 돌아갈 주소. 마지막으로 보던 조건을 붙인다. */
export const listAddress = (pathname) => `${pathname}${lastSearch.get(pathname) ?? ''}`

/** 주소에서 조건을 읽는다. 처음 값이 숫자인 조건(쪽 번호)은 1 이상의 수로 읽는다. */
export function listConditions(params, defaults) {
  return Object.fromEntries(
    Object.entries(defaults).map(([key, initial]) => {
      const value = params.get(key)
      if (value === null) return [key, initial]
      if (typeof initial !== 'number') return [key, value]
      const number = Number(value)
      return [key, Number.isInteger(number) && number > 0 ? number : initial]
    }),
  )
}

/** 조건을 바꾼 새 주소. 다른 조건을 바꾸면 첫 쪽부터 다시 본다. */
export function nextConditions(params, patch, defaults) {
  const next = new URLSearchParams(params)
  if (!('page' in patch)) next.delete('page')
  for (const [key, value] of Object.entries(patch)) {
    if (value == null || String(value) === String(defaults[key])) next.delete(key)
    else next.set(key, String(value))
  }
  return next
}

/** 목록의 조건. `const [conditions, change] = useListConditions({ keyword: '', page: 1 })` */
export function useListConditions(defaults) {
  const [params, setParams] = useSearchParams()
  const change = (patch) => setParams((current) => nextConditions(current, patch, defaults), { replace: true })
  return [listConditions(params, defaults), change]
}
