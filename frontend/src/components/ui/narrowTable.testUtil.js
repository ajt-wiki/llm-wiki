// 표를 휴대폰 폭(sm 미만)에서 본 모습을 정적 HTML로 따지는 도우미. 시험에서만 쓴다.

// 좁은 화면에서 숨기는 칸(max-sm:hidden)을 뺀 HTML. 남은 글은 휴대폰에서도 보인다.
// 칸 안에 칸이 들어가지 않으므로 가장 가까운 닫는 태그까지 지우면 된다.
export const visibleOnPhone = (html) =>
  html.replace(/<(td|th)\b[^>]*max-sm:hidden[^>]*>.*?<\/\1>/g, '')

// 표의 최소 너비가 좁은 화면에도 걸려 옆으로 밀어야 하는지.
export const scrollsOnPhone = (html) => /<table class="[^"]*(?<![\w:-])min-w-\[/.test(html)

// 좁은 화면에서만 보이는 묶음(sm:hidden)을 뺀 HTML. 넓은 화면에서 보이는 모습이다.
export function visibleOnDesktop(html) {
  let out = html
  for (let start = out.search(/<div class="[^"]*(?<![\w:-])sm:hidden/); start >= 0; start = out.search(/<div class="[^"]*(?<![\w:-])sm:hidden/)) {
    let depth = 0
    const tag = /<(\/?)div\b[^>]*>/g
    tag.lastIndex = start
    let end = out.length
    for (let match = tag.exec(out); match; match = tag.exec(out)) {
      depth += match[1] ? -1 : 1
      if (depth === 0) {
        end = tag.lastIndex
        break
      }
    }
    out = out.slice(0, start) + out.slice(end)
  }
  return out
}
