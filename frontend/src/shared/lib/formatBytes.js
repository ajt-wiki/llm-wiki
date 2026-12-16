const UNITS = ['KB', 'MB', 'GB', 'TB']

/** 바이트를 사람이 읽는 용량으로 바꾼다. 10보다 작을 때만 소수 한 자리를 보여 준다. */
export function formatBytes(bytes) {
  let value = bytes / 1024
  let unit = 0
  while (Math.round(value) >= 1024 && unit < UNITS.length - 1) {
    value /= 1024
    unit += 1
  }
  if (unit === 0) return `${bytes === 0 ? 0 : Math.max(1, Math.round(value))} KB`
  return `${value < 10 ? Number(value.toFixed(1)) : Math.round(value)} ${UNITS[unit]}`
}
