import { useState } from 'react'

/**
 * 칸에 적는 글. 주소나 단추로 조건이 바뀌면 칸의 글도 따라 바뀐다.
 * 칸을 새로 만들지 않으므로 Enter 로 찾은 뒤에도 초점이 남아 이어서 고칠 수 있다.
 */
export function useFollowingText(value) {
  const [text, setText] = useState(value)
  const [last, setLast] = useState(value)
  if (value !== last) {
    setLast(value)
    setText(value)
  }
  return [text, setText]
}
