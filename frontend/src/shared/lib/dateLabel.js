// 목록에 적는 날짜. 올해면 「12월 14일」, 다른 해면 「2025년 12월 14일」.
export function dayLabel(value, now = new Date()) {
  if (!value) return ''
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return ''
  const day = `${date.getMonth() + 1}월 ${date.getDate()}일`
  return date.getFullYear() === now.getFullYear() ? day : `${date.getFullYear()}년 ${day}`
}

// 기록에 적는 때. 「12월 14일 오후 3:05」.
export function dayTimeLabel(value, now = new Date()) {
  const day = dayLabel(value, now)
  if (!day) return ''
  const date = new Date(value)
  const hour = date.getHours()
  const minute = String(date.getMinutes()).padStart(2, '0')
  return `${day} ${hour < 12 ? '오전' : '오후'} ${hour % 12 || 12}:${minute}`
}
