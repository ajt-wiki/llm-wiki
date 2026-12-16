import {
  FILE_MIME_TYPES,
  MAX_FILE_SIZE_BYTES,
  MAX_UPLOAD_FILE_COUNT,
  MAX_UPLOAD_TOTAL_SIZE_BYTES,
} from '@/shared/constants/enums'

function fileExtensionOf(fileName) {
  const extensionStart = fileName?.lastIndexOf('.') ?? -1
  if (extensionStart < 1) return ''
  return fileName.slice(extensionStart + 1).toLowerCase()
}

/**
 * 고른 파일을 올릴 수 있는 것과 없는 것으로 나눈다.
 *
 * input의 accept는 파일 대화상자 필터일 뿐이고(‘모든 파일’로 우회 가능), 드래그&드롭은 accept를
 * 아예 무시한다. 서버가 확장자와 MIME을 다시 검증하므로, 이 검사는 못 쓸 파일을 올리기 전에
 * 알려 주는 용도다.
 *
 * @param queuedCount,queuedBytes 이미 쌓인 파일. 개수·총합 제한은 이것까지 합쳐서 본다.
 * @returns {Promise<{accepted: File[], errorMessage: string|null}>}
 */
export async function checkUploadFiles(
  fileList,
  { accept, validateFileContent, queuedCount = 0, queuedBytes = 0 },
) {
  const rejected = []
  const accepted = []
  let runningCount = queuedCount
  let runningBytes = queuedBytes

  for (const file of Array.from(fileList ?? [])) {
    const extension = fileExtensionOf(file.name)
    if (!accept.includes(extension)) {
      rejected.push(`${file.name} (지원하지 않는 형식)`)
      continue
    }
    // 확장자만 바꿔치기한 파일 걸러내기. 브라우저가 type을 비워 보내는 경우가 있어
    // 값이 있을 때만 대조한다(비었으면 백엔드 검증에 맡긴다).
    const allowedMimeTypes = FILE_MIME_TYPES[extension] ?? []
    if (file.type && !allowedMimeTypes.includes(file.type)) {
      rejected.push(`${file.name} (확장자와 파일 형식이 다름)`)
      continue
    }
    if (file.size > MAX_FILE_SIZE_BYTES) {
      rejected.push(`${file.name} (20MB 초과)`)
      continue
    }
    if (validateFileContent && !(await validateFileContent(file, extension))) {
      rejected.push(`${file.name} (확장자와 실제 파일 형식이 다름)`)
      continue
    }
    if (runningCount + 1 > MAX_UPLOAD_FILE_COUNT) {
      rejected.push(`${file.name} (한 번에 ${MAX_UPLOAD_FILE_COUNT}개까지)`)
      continue
    }
    if (runningBytes + file.size > MAX_UPLOAD_TOTAL_SIZE_BYTES) {
      rejected.push(`${file.name} (합계 100MB 초과)`)
      continue
    }
    runningCount += 1
    runningBytes += file.size
    accepted.push(file)
  }

  if (rejected.length === 0) return { accepted, errorMessage: null }
  const extra = rejected.length > 1 ? ` 외 ${rejected.length - 1}개` : ''
  return {
    accepted,
    errorMessage: `${rejected[0]}${extra}는 업로드할 수 없습니다. ${accept
      .map((extension) => extension.toUpperCase())
      .join(' · ')} · 파일당 20MB · 최대 ${MAX_UPLOAD_FILE_COUNT}개 · 합계 100MB까지 가능합니다.`,
  }
}
