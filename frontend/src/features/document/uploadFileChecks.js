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

// 서버가 읽지 못하는 문서 형식. 안 된다고만 하면 다음에 무엇을 할지 모르므로 바꾸는 방법을 적는다.
const HOW_TO_CONVERT = {
  hwp: '한글에서 PDF로 저장해 올려 주세요.',
  hwpx: '한글에서 PDF로 저장해 올려 주세요.',
  doc: '워드에서 DOCX나 PDF로 저장해 올려 주세요.',
  ppt: '파워포인트에서 PDF로 저장해 올려 주세요.',
  pptx: '파워포인트에서 PDF로 저장해 올려 주세요.',
  xls: '엑셀에서 PDF로 저장해 올려 주세요.',
  xlsx: '엑셀에서 PDF로 저장해 올려 주세요.',
}

const UNKNOWN_TYPE = 'application/octet-stream'

// 형식을 이름의 형식으로 맞춘 같은 파일. 그대로 보내면 서버가 형식을 알 수 없다.
function withTypeOf(file, type) {
  if (!type || !(file instanceof Blob)) return file
  return new File([file], file.name, { type, lastModified: file.lastModified })
}

const sameFile = (left, right) =>
  left.name === right.name && left.size === right.size && left.lastModified === right.lastModified

/**
 * 고른 파일을 올릴 수 있는 것과 없는 것으로 나눈다.
 *
 * input의 accept는 파일 대화상자 필터일 뿐이고(‘모든 파일’로 우회 가능), 드래그&드롭은 accept를
 * 아예 무시한다. 서버가 확장자와 MIME을 다시 검증하므로, 이 검사는 못 쓸 파일을 올리기 전에
 * 알려 주는 용도다.
 *
 * @param queuedCount,queuedBytes 이미 쌓인 파일. 개수·총합 제한은 이것까지 합쳐서 본다.
 * @param queued 이미 담은 파일(File[]). 같은 파일을 다시 고르면 건너뛴다.
 * @returns {Promise<{accepted: File[], errorMessage: string|null}>}
 */
export async function checkUploadFiles(
  fileList,
  { accept, validateFileContent, queuedCount = 0, queuedBytes = 0, queued = [] },
) {
  const rejected = []
  const accepted = []
  let runningCount = queuedCount
  let runningBytes = queuedBytes

  for (const file of Array.from(fileList ?? [])) {
    if ([...queued, ...accepted].some((other) => sameFile(other, file))) continue
    const reject = (reason) => rejected.push({ name: file.name, reason })
    const extension = fileExtensionOf(file.name)
    if (!accept.includes(extension)) {
      reject(HOW_TO_CONVERT[extension] ?? `${formatNames(accept)} 파일만 올릴 수 있습니다.`)
      continue
    }
    // 확장자만 바꿔치기한 파일 걸러내기. 브라우저는 .md·.csv처럼 운영체제가 모르는 형식을
    // 비우거나 application/octet-stream으로 알리므로, 그때는 내용 검사에 맡긴다.
    const allowedMimeTypes = FILE_MIME_TYPES[extension] ?? []
    const unknownType = !file.type || file.type === UNKNOWN_TYPE
    if (!unknownType && !allowedMimeTypes.includes(file.type)) {
      reject('이름에 적힌 형식과 실제 형식이 다릅니다. 원래 프로그램에서 다시 저장해 주세요.')
      continue
    }
    if (file.size > MAX_FILE_SIZE_BYTES) {
      reject('20MB를 넘습니다. 나누거나 줄여서 올려 주세요.')
      continue
    }
    if (validateFileContent && !(await validateFileContent(file, extension))) {
      reject('이름에 적힌 형식과 실제 형식이 다릅니다. 원래 프로그램에서 다시 저장해 주세요.')
      continue
    }
    if (runningCount + 1 > MAX_UPLOAD_FILE_COUNT) {
      reject(`한 번에 ${MAX_UPLOAD_FILE_COUNT}개까지 올릴 수 있습니다.`)
      continue
    }
    if (runningBytes + file.size > MAX_UPLOAD_TOTAL_SIZE_BYTES) {
      reject('한 번에 모두 합쳐 100MB까지 올릴 수 있습니다.')
      continue
    }
    runningCount += 1
    runningBytes += file.size
    accepted.push(unknownType ? withTypeOf(file, allowedMimeTypes[0]) : file)
  }

  if (rejected.length === 0) return { accepted, errorMessage: null }
  const [first, ...rest] = rejected
  const extra = rest.length > 0 ? ` 외 ${rest.length}개` : ''
  return { accepted, errorMessage: `「${first.name}」${extra} 파일은 올리지 못했습니다. ${first.reason}` }
}

/** 올릴 수 있는 형식을 사람이 읽는 말로. ['pdf', 'txt'] → 'PDF, TXT' */
export const formatNames = (accept) => accept.map((extension) => extension.toUpperCase()).join(', ')
