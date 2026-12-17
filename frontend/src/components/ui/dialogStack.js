// 겹쳐 뜬 창의 차례. Esc 와 Tab 은 맨 위의 창에만 듣는다.
export function createDialogStack() {
  let stack = []
  return {
    /** 창을 맨 위에 올리고, 닫을 때 부를 함수를 돌려준다. */
    open(id) {
      stack = [...stack, id]
      return () => {
        stack = stack.filter((item) => item !== id)
      }
    },
    isTop: (id) => stack.at(-1) === id,
    isEmpty: () => stack.length === 0,
  }
}

/** 창 안에서 Tab 을 눌렀을 때 옮길 자리. 브라우저가 알아서 옮겨도 되면 null. index -1 은 창 자체다. */
export function nextFocusIndex({ index, count, backward }) {
  if (backward) return index <= 0 ? count - 1 : null
  return index === -1 || index === count - 1 ? 0 : null
}
