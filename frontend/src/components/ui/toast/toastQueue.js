const MAX_TOASTS = 2
const DURATION = 5000

/** 알림을 띄워 두는 시간(ms). 0이면 닫을 때까지 남긴다. 실패는 무엇이 안 됐는지 읽어야 하므로 남긴다. */
export const durationOf = (tone) => (tone === 'error' ? 0 : DURATION)

/** 새 알림을 맨 아래에 더한다. 같은 말은 새 것으로 바꾸고, 많으면 오래된 것부터 치운다. */
export function addToast(toasts, toast) {
  const others = toasts.filter((item) => item.tone !== toast.tone || item.title !== toast.title)
  return [...others, toast].slice(-MAX_TOASTS)
}
