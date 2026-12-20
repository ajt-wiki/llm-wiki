const DAY_MS = 24 * 60 * 60 * 1000

// 완전히 지워지기까지 남은 날. 하루가 안 남았어도 「1일」로 센다 — 0일이면 이미 지워진 것처럼 읽힌다.
export function daysUntilPurge(purgeAt, now = new Date()) {
  const left = new Date(purgeAt).getTime() - now.getTime()
  if (Number.isNaN(left)) return null
  return Math.max(1, Math.ceil(left / DAY_MS))
}
