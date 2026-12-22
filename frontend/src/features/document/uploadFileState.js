/** 올리는 파일 하나를 목록에 어떻게 적을지. currentIndex는 지금 처리하는 차례이고, 다 끝나면 파일 수와 같다. */
export function uploadFileStateOf({ index, currentIndex, failed, progress, uploadsToServer }) {
  if (failed) return { tone: 'danger', label: '올리지 못함' }
  if (index < currentIndex) return { tone: 'success', label: uploadsToServer ? '올림' : '담음' }
  if (index > currentIndex) return { tone: 'neutral', label: '기다림' }
  return { tone: 'info', label: uploadsToServer ? `올리는 중 ${progress ?? 0}%` : '담는 중' }
}
