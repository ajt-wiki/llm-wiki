/** 파일 이름을 이름과 형식으로 나눈다. 형식은 화면에서 배지로 보여 준다. */
export function splitFileName(fileName) {
  const text = fileName ?? ''
  const dot = text.lastIndexOf('.')
  if (dot <= 0 || dot === text.length - 1) return { name: text, extension: '' }
  return { name: text.slice(0, dot), extension: text.slice(dot + 1).toUpperCase() }
}

export function fileSizeLabel(bytes) {
  if (!Number.isFinite(bytes)) return ''
  const mb = bytes / (1024 * 1024)
  return mb >= 1 ? `${mb.toFixed(1)} MB` : `${Math.max(1, Math.round(bytes / 1024))} KB`
}
