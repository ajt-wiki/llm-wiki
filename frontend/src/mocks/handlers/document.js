import { http, HttpResponse } from 'msw'
import { ADMIN_INSTRUCTION_CATEGORY, ALL_SCOPE_KEY, DOCUMENT_APPROVAL, FILE_MIME_TYPES } from '@/shared/constants/enums'
import {
  documents,
  documentCategories,
  aiJobs,
  canManageSpace,
  canReadSpace,
  currentUser,
  isSuperAdmin,
  managesAnySpace,
  findSpace,
  findWikiById,
  recordActivity,
  session,
  findUserById,
  findDocumentById,
  findDocumentCategoryById,
  issueDocumentId,
  issueJobId,
  issueCategoryId,
} from '../db'
import { createSamplePdfBlob } from '../fixtures/samplePdf'
import { documentBusyError, forbidden, mockError } from '../errors'

// 카테고리 응답 모양. 백엔드처럼 승인 전 자료까지 모든 문서를 센다.
function withDocumentCount(category) {
  return {
    ...category,
    documentCount: documents.filter((document) => document.documentCategoryId === category.documentCategoryId).length,
  }
}

const reservedCategory = () =>
  mockError(
    409,
    'DOCUMENT_CATEGORY_RESERVED',
    '「관리자 지시」 카테고리는 AI로 위키를 고칠 때 지시를 남기는 곳이라 이름을 바꾸거나 지울 수 없습니다.',
  )

// 미리보기 렌더러를 목 모드에서도 실제로 돌려 보기 위한 파일 본문.
// txt·md·csv·pdf 는 실제로 파싱 가능한 바이트를 내려준다.
// docx·xlsx 는 zip 컨테이너라 목으로 만들지 않는다 → 미리보기는 "표시할 수 없습니다"로 떨어지고,
// 실제 파일 확인은 백엔드를 붙여서 한다.
function mockFileBlob(doc) {
  const extension = doc.originalFileName?.split('.').pop()?.toLowerCase()

  if (extension === 'pdf') return createSamplePdfBlob(doc.documentId)

  if (extension === 'md') {
    return new Blob(
      [
        `# ${doc.originalFileName}\n\n목 API가 내려주는 마크다운 원본입니다.\n\n## 표\n\n| 항목 | 값 |\n| --- | --- |\n| 문서 ID | ${doc.documentId} |\n| 상태 | ${doc.status} |\n\n- 목록 항목 1\n- 목록 항목 2\n`,
      ],
      { type: 'text/markdown' },
    )
  }

  if (extension === 'csv') {
    return new Blob(
      ['일정명,시작일,종료일,담당부서\n전사 워크샵,2026-09-01,2026-09-02,경영지원\n정기 점검,2026-09-15,2026-09-15,개발\n'],
      { type: 'text/csv' },
    )
  }

  if (extension === 'txt') {
    return new Blob([`${doc.originalFileName}\n\n목 API가 내려주는 텍스트 원본입니다.\n한글 인코딩 확인용 문장입니다.\n`], {
      type: 'text/plain',
    })
  }

  return new Blob(['mock file content'], { type: doc.mimeType })
}

const isApproved = (doc) => doc.approvalStatus === DOCUMENT_APPROVAL.APPROVED
const isClassified = (doc) => Boolean(doc.documentCategoryId)

// 공간을 정하지 않은 자료는 올린 사람만, 승인 전 자료는 올린 사람과 공간 관리자만 본다.
// 지운 자료는 「지운 자료」에서만 보인다(서버와 같다).
function canRead(doc) {
  if (doc.deletedAt) return false
  if (doc.uploaderId === session.userId) return true
  if (!isClassified(doc)) return false
  return isApproved(doc) ? canReadSpace(doc.scopeKey) : canManageSpace(doc.scopeKey)
}

// 승인 전까지는 올린 사람도 바꾸고 거둘 수 있다. 승인된 뒤에는 공간 관리자만 고친다.
const canChange = (doc) =>
  (doc.uploaderId === session.userId && !isApproved(doc)) || (isClassified(doc) && canManageSpace(doc.scopeKey))

const notFound = () => mockError(404, 'DOCUMENT_NOT_FOUND', '문서가 없거나 접근할 수 없습니다.')

// 지운 자료를 되살릴 수 있는 날 수. 서버 Document.TRASH_DAYS 와 같다.
const TRASH_DAYS = 30
const DAY_MS = 24 * 60 * 60 * 1000

function moveToTrash(doc) {
  doc.deletedAt = new Date().toISOString()
  doc.deletedBy = session.userId
  doc.status = 'uploaded'
  doc.failureReason = null
  doc.documentWikiRefs = []
}

const findDeleted = (documentId) => {
  const doc = findDocumentById(documentId)
  return doc?.deletedAt ? doc : null
}

// 볼 수 있는 문서만 찾는다. 못 보는 문서는 없는 문서와 같은 답을 받는다.
function findReadable(documentId) {
  const doc = findDocumentById(documentId)
  return doc && canRead(doc) ? doc : null
}

// 같은 공간의 자료를 한 작업으로 읽는다. 함께 올린 파일은 작업 하나다(서버와 같다).
function createJob(docOrDocs, { changeType = 'document_added' } = {}) {
  const docs = Array.isArray(docOrDocs) ? docOrDocs : [docOrDocs]
  const jobId = issueJobId()
  aiJobs.push({
    jobId,
    scopeKey: docs[0].scopeKey,
    requesterId: session.userId,
    documentIds: docs.map((doc) => doc.documentId),
    status: 'processing',
    documentResults: docs.map((doc, index) => ({
      documentId: doc.documentId,
      originalFileName: doc.originalFileName,
      changeType,
      order: index + 1,
      // 옮겨 간 자료를 옛 공간에서 빼는 일은 자료의 상태와 따로 진행된다.
      status: changeType === 'document_removed' ? 'uploaded' : doc.status,
      currentStage: null,
      summary: null,
      failureReason: null,
      affectedWikis: [],
    })),
    createdAt: new Date().toISOString(),
    startedAt: new Date().toISOString(),
    finishedAt: null,
    failureReason: null,
  })
  return jobId
}

function toListItem(doc) {
  const category = findDocumentCategoryById(doc.documentCategoryId)
  const uploader = findUserById(doc.uploaderId)
  return {
    documentId: doc.documentId,
    originalFileName: doc.originalFileName,
    mimeType: doc.mimeType,
    fileSize: doc.fileSize,
    documentCategoryId: doc.documentCategoryId,
    documentCategoryName: category?.name ?? null,
    scopeKey: doc.scopeKey,
    spaceName: findSpace(doc.scopeKey)?.name ?? null,
    status: doc.status,
    approvalStatus: doc.approvalStatus,
    rejectionReason: doc.rejectionReason ?? null,
    contentHash: contentHashOf(doc),
    failureReason: doc.failureReason,
    wikiCount: doc.documentWikiRefs.length,
    relatedWikis: relatedWikisOf(doc),
    versionNo: doc.versionNo ?? 1,
    uploadedBy: uploader ? { userId: uploader.userId, name: uploader.name } : null,
    uploadedAt: doc.uploadedAt,
    updatedAt: doc.updatedAt ?? doc.uploadedAt,
    ...pendingRemovalOf(doc),
  }
}

// 옮겨 나온 공간 가운데 위키에서 아직 빼지 못한 곳. 그 공간으로 되돌려 옮겼으면 자료 자신의 작업이 맞춘다.
const leftSpaceOf = (doc) =>
  doc.pendingRemovalScopeKey && doc.pendingRemovalScopeKey !== doc.scopeKey ? doc.pendingRemovalScopeKey : null

// 서버(requireNoPendingRemoval)와 같다. 볼 수 없는 공간은 이름을 대지 않고, 뺄 수 없는 사람에게는 누가 할 수 있는지 알린다.
function removalPendingError(doc, exceptScopeKey = null) {
  const pending = doc.pendingRemovalScopeKey
  if (!pending || pending === exceptScopeKey) return null
  if (pending === doc.scopeKey) {
    return mockError(
      409,
      'DOCUMENT_REMOVAL_PENDING',
      '되돌려 옮긴 이 자료의 옛 내용이 아직 위키에 남아 있습니다. 먼저 「다시 시도」를 눌러 주세요.',
    )
  }
  const where = canReadSpace(pending)
    ? `옮기기 전 공간 「${findSpace(pending)?.name ?? pending}」의 위키`
    : '옮기기 전 공간의 위키'
  const next = canManageSpace(pending)
    ? '먼저 「다시 시도」를 눌러 주세요.'
    : '그 공간의 관리자나 최고관리자가 먼저 「다시 시도」를 눌러야 합니다.'
  return mockError(409, 'DOCUMENT_REMOVAL_PENDING', `${where}에서 이 자료를 아직 빼지 못했습니다. ${next}`)
}

// 같은 내용인지 가리는 값. 서버의 contentHash 를 대신한다(목의 contentHash 는 자료마다 다르다).
async function contentKeyOf(file) {
  const text = await file.text()
  let hash = 0
  for (let index = 0; index < text.length; index += 1) hash = (hash * 31 + text.charCodeAt(index)) | 0
  return `${file.size}:${hash}`
}

// 옮기기 전 공간의 위키에서 아직 빼지 못했으면 그 공간. 서버와 같이 볼 수 없는 공간은 키도 이름도 알리지 않는다.
function pendingRemovalOf(doc) {
  const pending = leftSpaceOf(doc)
  const visible = pending && canReadSpace(pending) ? pending : null
  return {
    removalPending: Boolean(pending),
    pendingRemovalScopeKey: visible,
    pendingRemovalSpaceName: visible ? (findSpace(visible)?.name ?? null) : null,
  }
}

const relatedWikisOf = (doc) =>
  doc.documentWikiRefs
    .map(findWikiById)
    .filter(Boolean)
    .map(({ wikiId, title }) => ({ wikiId, title }))

function toDetail(doc) {
  const reviewer = findUserById(doc.reviewerId)
  return {
    ...toListItem(doc),
    reviewedBy: reviewer ? { userId: reviewer.userId, name: reviewer.name } : null,
    reviewedAt: doc.reviewedAt ?? null,
    downloadUrl: `/api/v1/documents/${doc.documentId}/file`,
  }
}

const retention = {
  keepCount: null,
  minimumAgeDays: 30,
  stored: { count: 214, bytes: 1288490189 },
  updatedByName: null,
  updatedAt: null,
}

// 실제로는 파일의 SHA-256이다. 목에서는 파일을 바꿀 때마다 달라지기만 하면 된다.
const contentHashOf = (doc) => `mock-${doc.documentId}-${doc.fileRevision ?? 0}`

// 버전·날짜 표시를 뺀 이름. 서버의 비교보다 훨씬 단순하다.
const baseNameOf = (doc) =>
  doc.originalFileName.replace(/\.[^.]+$/, '').replace(/[_\s-]*(v?\d+|개정|최종|수정)+/g, '')

// 다시 검토되면 올린 사람에게 새로 알린다(rejectionSeenAt 을 비운다). 처음부터 있던 목 자료는 본 것으로 둔다.
function review(doc, approvalStatus, rejectionReason = null) {
  Object.assign(doc, {
    approvalStatus,
    rejectionReason,
    reviewerId: session.userId,
    reviewedAt: new Date().toISOString(),
    rejectionSeenAt: null,
  })
}

const WIKI_SOURCE_TYPES = ['txt', 'md', 'pdf', 'docx']

// 서버(UploadFileType)처럼 확장자와 형식을 맞춰 본다. 브라우저가 형식을 모르면 확장자의 대표 형식으로 둔다.
// 서버는 내용까지 보지만 목은 이름만 본다.
function mimeTypeOf(file) {
  const extension = file?.name?.includes('.') ? file.name.split('.').pop().toLowerCase() : ''
  const allowed = WIKI_SOURCE_TYPES.includes(extension) ? FILE_MIME_TYPES[extension] : []
  if (allowed.includes(file.type)) return file.type
  if (!file.type || file.type === 'application/octet-stream') return allowed[0] ?? null
  return null
}

const unsupportedFile = () =>
  mockError(400, 'INVALID_DOCUMENT_UPLOAD', 'TXT, MD, PDF, DOCX 파일만 업로드할 수 있습니다.')

// 걷어내기가 한 번 실패한 문서. 두 번째 삭제 요청은 성공시켜 재시도 흐름을 볼 수 있게 한다.
const deleteFailedOnce = new Set()

export const documentHandlers = [
  // POST /documents — 관리하는 공간이면 바로 승인하고 AI가 읽는다. 아니면 승인 대기.
  http.post('/api/v1/documents', async ({ request }) => {
    const form = await request.formData()
    const files = form.getAll('files')
    const documentCategoryId = form.get('documentCategoryId')
    const scopeKey = form.get('scopeKey')
    if (files.length === 0 || Boolean(documentCategoryId) !== Boolean(scopeKey)) {
      return mockError(400, 'INVALID_DOCUMENT_UPLOAD', '파일 형식, 개수 또는 용량 제한을 확인해주세요.')
    }
    if (files.some((file) => !mimeTypeOf(file))) return unsupportedFile()
    if (scopeKey && !canReadSpace(scopeKey)) return forbidden()

    const approvalStatus =
      scopeKey && canManageSpace(scopeKey) ? DOCUMENT_APPROVAL.APPROVED : DOCUMENT_APPROVAL.PENDING
    const createdAt = new Date().toISOString()
    const contentKeys = await Promise.all(files.map(contentKeyOf))
    const documentIds = files.map((file, index) => {
      const documentId = issueDocumentId()
      documents.push({
        documentId,
        // 서버처럼 자모로 풀린 한글 이름(맥)을 붙인 꼴로 저장한다.
        originalFileName: file.name?.normalize('NFC') ?? `문서-${documentId}`,
        mimeType: mimeTypeOf(file),
        fileSize: file.size ?? 0,
        contentKey: contentKeys[index],
        documentCategoryId,
        scopeKey: scopeKey ?? ALL_SCOPE_KEY,
        status: 'uploaded',
        approvalStatus,
        failureReason: null,
        documentWikiRefs: [],
        uploaderId: session.userId,
        uploadedAt: createdAt,
      })
      return documentId
    })
    // 공간 관리자가 공간을 정해 올렸으면 AI가 바로 읽는다. 구성원이 올렸거나 공간을 정하지 않았으면 기다린다.
    const jobId =
      approvalStatus === DOCUMENT_APPROVAL.APPROVED ? createJob(documentIds.map((id) => findDocumentById(id))) : null
    return HttpResponse.json(
      { documentIds, scopeKey: scopeKey ?? ALL_SCOPE_KEY, status: 'uploaded', approvalStatus, createdAt, jobId },
      { status: 202 },
    )
  }),

  http.get('/api/v1/documents', ({ request }) => {
    const url = new URL(request.url)
    const page = Number(url.searchParams.get('page') ?? '1')
    const size = Number(url.searchParams.get('size') ?? '20')
    const scopeKey = url.searchParams.get('scopeKey')
    const categoryId = url.searchParams.get('categoryId')
    const status = url.searchParams.get('status')
    const keyword = url.searchParams.get('keyword')
    const fileType = url.searchParams.get('fileType')
    const approvalStatus = url.searchParams.get('approvalStatus')
    const uploaderId = url.searchParams.get('uploaderId')
    const classified = url.searchParams.get('classified')
    const [sortKey, direction] = (url.searchParams.get('sort') ?? 'createdAt,desc').split(',')

    let filtered = documents.filter(canRead)
    if (scopeKey) filtered = filtered.filter((d) => d.scopeKey === scopeKey)
    if (categoryId) filtered = filtered.filter((d) => d.documentCategoryId === categoryId)
    if (status) filtered = filtered.filter((d) => d.status === status)
    if (fileType) filtered = filtered.filter((d) => d.originalFileName.toLowerCase().endsWith(`.${fileType}`))
    if (approvalStatus) filtered = filtered.filter((d) => isClassified(d) && d.approvalStatus === approvalStatus)
    if (uploaderId) filtered = filtered.filter((d) => d.uploaderId === uploaderId)
    if (classified) filtered = filtered.filter((d) => isClassified(d) === (classified === 'true'))
    if (keyword) filtered = filtered.filter((d) => d.originalFileName.includes(keyword))
    const sortValue = (doc) =>
      sortKey === 'originalFileName'
        ? doc.originalFileName
        : (sortKey === 'updatedAt' && doc.updatedAt) || doc.uploadedAt
    filtered.sort((left, right) => sortValue(left).localeCompare(sortValue(right), 'ko') * (direction === 'asc' ? 1 : -1))

    const totalCount = filtered.length
    const totalPages = Math.max(1, Math.ceil(totalCount / size))
    const items = filtered.slice((page - 1) * size, page * size).map(toListItem)

    return HttpResponse.json({ items, page, size, totalCount, totalPages })
  }),

  http.get('/api/v1/documents/:documentId', ({ params }) => {
    const doc = findReadable(params.documentId)
    if (!doc) return notFound()
    return HttpResponse.json(toDetail(doc))
  }),

  // PATCH /documents/:documentId — 공간·카테고리 지정과 이동. 승인된 자료를 옮기면 재처리 jobId를 준다.
  http.patch('/api/v1/documents/:documentId', async ({ request, params }) => {
    const doc = findReadable(params.documentId)
    if (!doc) return notFound()
    const { documentCategoryId, scopeKey } = await request.json()
    const first = !isClassified(doc)
    if (!first && !canManageSpace(doc.scopeKey)) return forbidden()
    if (!canReadSpace(scopeKey)) return forbidden()
    const moved = !first && doc.scopeKey !== scopeKey
    if (moved && !canManageSpace(scopeKey)) return forbidden()
    const busy = documentBusyError(doc)
    if (busy) return busy
    // 옛 공간에서 빼지 못한 자료는 그 공간으로만 되돌려 옮길 수 있다(서버와 같다).
    const pending = moved && removalPendingError(doc, scopeKey)
    if (pending) return pending

    // 서버처럼 AI가 한 번도 읽지 않은 자료는 분류와 파일 자리만 맞추고 작업을 만들지 않는다.
    const unprocessed = doc.status === 'uploaded' && !(doc.documentWikiRefs ?? []).length
    const previousScopeKey = doc.scopeKey
    const hadWiki = (doc.documentWikiRefs ?? []).length > 0
    Object.assign(doc, { documentCategoryId, scopeKey })
    if (first && canManageSpace(scopeKey)) doc.approvalStatus = DOCUMENT_APPROVAL.APPROVED
    if (moved) recordActivity('document_moved', { scopeKey, target: doc.originalFileName })
    let jobId = null
    const reprocessJobs = []
    if (!unprocessed) {
      // 옛 공간에서 빼는 작업과 새 공간에서 읽는 작업이 함께 돈다. 옛 공간 위키는 더는 이 자료를 근거로 삼지 않는다.
      if (moved && hadWiki) {
        reprocessJobs.push({
          scopeKey: previousScopeKey,
          jobId: createJob({ ...doc, scopeKey: previousScopeKey }, { changeType: 'document_removed' }),
        })
        doc.documentWikiRefs = []
      }
      // 빼지 못한 공간으로 되돌려 옮기면 그 공간에 남은 옛 본문을 바꾼다.
      const movingBack = moved && doc.pendingRemovalScopeKey === scopeKey
      doc.status = 'uploaded'
      doc.failureReason = null
      jobId = createJob(doc, { changeType: movingBack ? 'document_replaced' : 'document_added' })
      if (moved) reprocessJobs.push({ scopeKey, jobId })
    }
    // 서버(DocumentUpdateResponse)처럼 수정된 문서는 document 안에 담는다.
    return HttpResponse.json(
      { jobId, status: jobId ? 'waiting' : null, reprocessJobs, document: toDetail(doc) },
      { status: 202 },
    )
  }),

  // POST /documents/:documentId/approve — 본 파일의 contentHash가 지금 파일과 같아야 한다.
  http.post('/api/v1/documents/:documentId/approve', async ({ request, params }) => {
    const doc = findReadable(params.documentId)
    if (!doc) return notFound()
    if (!canManageSpace(doc.scopeKey)) return forbidden()
    if (doc.approvalStatus !== DOCUMENT_APPROVAL.PENDING) {
      return mockError(409, 'INVALID_DOCUMENT_STATUS', '승인을 기다리는 자료가 아닙니다.')
    }
    const { contentHash } = await request.json()
    if (contentHash !== contentHashOf(doc)) {
      return mockError(409, 'DOCUMENT_CHANGED', '확인하는 동안 파일이 바뀌었습니다. 자료를 다시 열어 확인해주세요.')
    }
    review(doc, DOCUMENT_APPROVAL.APPROVED)
    recordActivity('document_approved', { scopeKey: doc.scopeKey, target: doc.originalFileName })
    return HttpResponse.json(
      {
        documentId: doc.documentId,
        approvalStatus: doc.approvalStatus,
        rejectionReason: null,
        jobId: createJob(doc),
      },
      { status: 202 },
    )
  }),

  http.post('/api/v1/documents/:documentId/reject', async ({ request, params }) => {
    const doc = findReadable(params.documentId)
    if (!doc) return notFound()
    if (!canManageSpace(doc.scopeKey)) return forbidden()
    const { reason } = await request.json()
    review(doc, DOCUMENT_APPROVAL.REJECTED, reason)
    recordActivity('document_rejected', {
      scopeKey: doc.scopeKey,
      target: doc.originalFileName,
      detail: reason,
    })
    return HttpResponse.json({
      documentId: doc.documentId,
      approvalStatus: doc.approvalStatus,
      rejectionReason: reason,
      jobId: null,
    })
  }),

  // GET /documents/:documentId/file — 목 파일 blob
  http.get('/api/v1/documents/:documentId/file', ({ params }) => {
    const doc = findReadable(params.documentId)
    if (!doc) return notFound()
    const blob = mockFileBlob(doc)
    return new HttpResponse(blob, {
      headers: {
        'Content-Type': blob.type || doc.mimeType,
        // 한글 파일명을 그대로 넣으면 Headers 생성이 ISO-8859-1 위반으로 터진다.
        // 백엔드(ContentDisposition.filename(name, UTF_8))와 같은 RFC 5987 형식으로 내려준다.
        'Content-Disposition': `attachment; filename*=UTF-8''${encodeURIComponent(doc.originalFileName)}`,
      },
    })
  }),

  // PUT /documents/:documentId/file — 파일 교체. 승인 전이면 파일만 바뀌고 AI 작업은 없다(jobId: null).
  http.put('/api/v1/documents/:documentId/file', async ({ request, params }) => {
    const doc = findReadable(params.documentId)
    if (!doc) return notFound()
    if (!canChange(doc)) return forbidden()
    const busy = documentBusyError(doc) ?? removalPendingError(doc)
    if (busy) return busy
    const file = (await request.formData()).get('file')
    if (!mimeTypeOf(file)) return unsupportedFile()
    const previous = { name: doc.originalFileName, versionNo: doc.versionNo ?? 1 }
    Object.assign(doc, {
      originalFileName: file.name.normalize('NFC'),
      mimeType: mimeTypeOf(file),
      fileSize: file.size,
      contentKey: await contentKeyOf(file),
      fileRevision: (doc.fileRevision ?? 0) + 1,
      status: 'uploaded',
    })
    let jobId = null
    if (isApproved(doc)) {
      doc.versionNo = previous.versionNo + 1
      jobId = createJob(doc, { changeType: 'document_replaced' })
      // 서버는 AI 가 위키에 반영을 마친 뒤에 남긴다. 목은 작업이 바로 끝나는 것으로 본다.
      const renamed = previous.name === file.name ? '' : `, 새 이름: ${file.name}`
      recordActivity('document_replaced', {
        scopeKey: doc.scopeKey,
        target: previous.name,
        detail: `${previous.versionNo}번째 → ${doc.versionNo}번째 버전${renamed}`,
      })
    } else {
      doc.approvalStatus = DOCUMENT_APPROVAL.PENDING
      doc.rejectionReason = null
    }
    return HttpResponse.json({ jobId, documentId: doc.documentId, status: doc.status }, { status: 202 })
  }),

  // GET /documents/:documentId/versions — 목에는 지난 버전이 없어 지금 버전만 내려준다.
  http.get('/api/v1/documents/:documentId/versions', ({ params }) => {
    const doc = findReadable(params.documentId)
    if (!doc) return notFound()
    const { uploadedBy } = toDetail(doc)
    return HttpResponse.json({
      keepAllVersions: Boolean(doc.keepAllVersions),
      keepCount: retention.keepCount,
      items: [{
        versionNo: doc.versionNo ?? 1,
        current: true,
        originalFileName: doc.originalFileName,
        mimeType: doc.mimeType,
        fileSize: doc.fileSize,
        uploadedBy,
        uploadedAt: doc.uploadedAt,
        fileRemoved: false,
        downloadUrl: `/api/v1/documents/${doc.documentId}/file`,
      }],
    })
  }),

  http.put('/api/v1/documents/:documentId/version-retention', async ({ request, params }) => {
    const doc = findReadable(params.documentId)
    if (!doc) return notFound()
    if (!canManageSpace(doc.scopeKey)) return forbidden()
    const { keepAll } = await request.json()
    doc.keepAllVersions = keepAll
    recordActivity('document_retention_changed', {
      scopeKey: doc.scopeKey,
      target: doc.originalFileName,
      detail: keepAll ? '모든 버전 보관 켬' : '모든 버전 보관 끔',
    })
    return new HttpResponse(null, { status: 204 })
  }),

  // 옛 버전 보관 설정. 목에는 옛 파일이 없어 개수와 용량은 지어낸 값이다.
  http.get('/api/v1/version-retention', () => (isSuperAdmin(currentUser()) ? HttpResponse.json(retention) : forbidden())),
  http.get('/api/v1/version-retention/preview', ({ request }) => {
    if (!isSuperAdmin(currentUser())) return forbidden()
    const keepCount = Number(new URL(request.url).searchParams.get('keepCount'))
    const count = Math.max(0, 47 - keepCount)
    return HttpResponse.json({ count, bytes: count * 6 * 1024 * 1024 })
  }),
  http.put('/api/v1/version-retention', async ({ request }) => {
    if (!isSuperAdmin(currentUser())) return forbidden()
    const { keepCount } = await request.json()
    if (keepCount !== null && !(keepCount >= 1 && keepCount <= 100)) {
      return mockError(400, 'INVALID_REQUEST', '남길 개수는 1개에서 100개까지 정할 수 있습니다.')
    }
    Object.assign(retention, { keepCount, updatedByName: currentUser().name, updatedAt: new Date().toISOString() })
    recordActivity('version_retention_changed', {
      target: '옛 버전 보관',
      detail: keepCount === null ? '모두 보관' : `최근 ${keepCount}개만 남기기`,
    })
    return HttpResponse.json(retention)
  }),

  // GET /documents/:documentId/similar — 같은 공간에서 이름이 같아 보이는 자료.
  http.get('/api/v1/documents/:documentId/similar', ({ request, params }) => {
    const doc = findReadable(params.documentId)
    if (!doc) return notFound()
    const scopeKey = new URL(request.url).searchParams.get('scopeKey')
    const items = documents
      .filter(
        (other) =>
          other !== doc && other.scopeKey === scopeKey && canRead(other) && baseNameOf(other) === baseNameOf(doc),
      )
      .map((other) => ({
        documentId: other.documentId,
        originalFileName: other.originalFileName,
        match: 'same_name',
        versionNo: other.versionNo ?? 1,
        status: other.status,
        approvalStatus: other.approvalStatus,
        updatedAt: other.uploadedAt,
        relatedWikis: relatedWikisOf(other),
      }))
    return HttpResponse.json({ items })
  }),

  // POST /documents/:documentId/versions — 올린 자료를 이 문서의 새 버전으로 만든다. 올린 자료는 사라진다.
  http.post('/api/v1/documents/:documentId/versions', async ({ request, params }) => {
    const doc = findReadable(params.documentId)
    const { uploadedDocumentId, contentHash } = await request.json()
    const uploaded = findReadable(uploadedDocumentId)
    if (!doc || !uploaded) return notFound()
    if (!canManageSpace(doc.scopeKey)) return forbidden()
    const pending = removalPendingError(doc)
    if (pending) return pending
    if (!isApproved(uploaded) && uploaded.uploaderId !== session.userId && contentHash !== contentHashOf(uploaded)) {
      return mockError(409, 'DOCUMENT_CHANGED', '확인하는 동안 파일이 바뀌었습니다. 자료를 다시 열어 확인해주세요.')
    }
    recordActivity('document_merged', {
      scopeKey: doc.scopeKey,
      target: doc.originalFileName,
      detail: `${findUserById(uploaded.uploaderId)?.name} 님이 올린 '${uploaded.originalFileName}' 을(를) 새 버전으로 합침`,
    })
    Object.assign(doc, {
      originalFileName: uploaded.originalFileName,
      mimeType: uploaded.mimeType,
      fileSize: uploaded.fileSize,
      contentKey: uploaded.contentKey,
      fileRevision: (doc.fileRevision ?? 0) + 1,
      versionNo: (doc.versionNo ?? 1) + 1,
      uploaderId: uploaded.uploaderId,
      status: 'uploaded',
    })
    documents.splice(documents.indexOf(uploaded), 1)
    const jobId = createJob(doc, { changeType: 'document_replaced' })
    return HttpResponse.json({ jobId, documentId: doc.documentId, status: doc.status }, { status: 202 })
  }),

  // DELETE /documents/:documentId — 202 + 재처리 jobId (204 아님, postman 계약 기준)
  http.delete('/api/v1/documents/:documentId', ({ params }) => {
    const doc = findReadable(params.documentId)
    if (!doc) return notFound()
    if (!canChange(doc)) return forbidden()
    const busy = documentBusyError(doc) ?? removalPendingError(doc)
    if (busy) return busy
    if (doc.uploaderId !== session.userId || isApproved(doc)) {
      recordActivity('document_deleted', { scopeKey: doc.scopeKey, target: doc.originalFileName })
    }
    const now = new Date().toISOString()

    // 공간에 들어간 자료는 30일 동안 「지운 자료」에 남긴다. 승인 전이거나 공간을 정하기 전 자료는 바로 지운다.
    const finish = () => {
      if (isClassified(doc) && isApproved(doc)) moveToTrash(doc)
      else documents.splice(documents.indexOf(doc), 1)
    }

    // 걷어낼 근거가 없으면(Wiki에 반영된 적 없음) 바로 지운다.
    // 실제 백엔드는 파싱 본문 유무로 가르지만 목 DB에는 그 필드가 없다 — 반영된 Wiki 유무가
    // 같은 것을 뜻한다(반영된 적 있으면 파싱 본문도 있었다).
    if (!(doc.documentWikiRefs ?? []).length) {
      finish()
      return HttpResponse.json(
        { deleted: true, reprocessRequired: false, jobId: null, scopeKey: doc.scopeKey, status: 'skipped' },
        { status: 202 },
      )
    }

    // S15P11B106-195: 걷어내기가 끝난 뒤에 지운다. 지금은 deleting 으로 두고 작업만 만든다.
    doc.status = 'deleting'
    const jobId = issueJobId()
    // 파일명에 '연차'가 들어간 문서는 걷어내기가 **처음 한 번만** 실패하도록 둔다.
    // 실패 화면(원본 유지 + 다시 삭제)과, 다시 삭제해서 복구되는 것까지 목으로 볼 수 있어야 한다.
    const fails = (doc.originalFileName ?? '').includes('연차') && !deleteFailedOnce.has(doc.documentId)
    if (fails) deleteFailedOnce.add(doc.documentId)
    if (fails) {
      doc.status = 'failed'
      doc.failureReason = 'Wiki 걷어내기가 시간 안에 끝나지 않았습니다.'
    } else {
      finish()
    }
    aiJobs.push({
      jobId,
      scopeKey: doc.scopeKey,
      requesterId: session.userId,
      documentIds: [doc.documentId],
      status: fails ? 'failed' : 'completed',
      documentResults: [{
        documentId: doc.documentId,
        originalFileName: doc.originalFileName,
        order: 1,
        status: fails ? 'failed' : 'completed',
        currentStage: fails ? 'parsing' : 'wiki_applied',
        summary: fails ? null : `${doc.originalFileName}을(를) 근거로 쓴 위키 문단을 걷어냈습니다.`,
        failureReason: fails ? 'Wiki 걷어내기가 시간 안에 끝나지 않았습니다.' : null,
        failureStage: fails ? 'agent_timeout' : null,
      }],
      createdAt: now,
      startedAt: now,
      finishedAt: now,
      failureReason: fails ? 'Wiki 걷어내기가 시간 안에 끝나지 않았습니다.' : null,
    })
    return HttpResponse.json(
      { deleted: false, reprocessRequired: true, jobId, scopeKey: doc.scopeKey, status: 'deleting' },
      { status: 202 },
    )
  }),

  // GET /deleted-documents — 관리하는 공간에서 지운 자료. 최근에 지운 것이 먼저다.
  http.get('/api/v1/deleted-documents', () => {
    if (!managesAnySpace()) return forbidden()
    const items = documents
      .filter((doc) => doc.deletedAt && canManageSpace(doc.scopeKey))
      .sort((left, right) => right.deletedAt.localeCompare(left.deletedAt))
      .map((doc) => ({
        documentId: doc.documentId,
        originalFileName: doc.originalFileName,
        mimeType: doc.mimeType,
        fileSize: doc.fileSize,
        versionNo: doc.versionNo ?? 1,
        documentCategoryName: findDocumentCategoryById(doc.documentCategoryId)?.name ?? null,
        scopeKey: doc.scopeKey,
        spaceName: findSpace(doc.scopeKey)?.name ?? null,
        deletedBy: { userId: doc.deletedBy, name: findUserById(doc.deletedBy)?.name ?? null },
        deletedAt: doc.deletedAt,
        purgeAt: new Date(new Date(doc.deletedAt).getTime() + TRASH_DAYS * DAY_MS).toISOString(),
      }))
    return HttpResponse.json({ items })
  }),

  // POST /deleted-documents/:documentId/restore — 되살리면 AI 가 다시 읽는다.
  http.post('/api/v1/deleted-documents/:documentId/restore', ({ params }) => {
    const doc = findDeleted(params.documentId)
    if (!doc) return notFound()
    if (!canManageSpace(doc.scopeKey)) return canReadSpace(doc.scopeKey) ? forbidden() : notFound()
    // 그 사이 같은 내용의 파일이 그 공간에 올라왔으면 되살리지 않는다(서버와 같다).
    const same = doc.contentKey
      && documents.find((other) =>
        other !== doc && !other.deletedAt && other.scopeKey === doc.scopeKey && other.contentKey === doc.contentKey)
    if (same) {
      return mockError(
        409,
        'DUPLICATE_DOCUMENT',
        isApproved(same)
          ? `'${doc.originalFileName}' 은(는) 이 공간에 이미 있는 '${same.originalFileName}' 와(과) 내용이 같습니다.`
          : `'${doc.originalFileName}' 와(과) 내용이 같은 파일이 이 공간에서 승인을 기다리고 있습니다.`,
      )
    }
    doc.deletedAt = null
    doc.deletedBy = null
    recordActivity('document_undeleted', { scopeKey: doc.scopeKey, target: doc.originalFileName })
    const jobId = createJob(doc)
    return HttpResponse.json({ documentId: doc.documentId, jobId, status: 'waiting' }, { status: 202 })
  }),

  // DELETE /deleted-documents/:documentId — 기한을 기다리지 않고 파일째 지운다.
  http.delete('/api/v1/deleted-documents/:documentId', ({ params }) => {
    const doc = findDeleted(params.documentId)
    if (!doc) return notFound()
    if (!canManageSpace(doc.scopeKey)) return canReadSpace(doc.scopeKey) ? forbidden() : notFound()
    recordActivity('document_purged', {
      scopeKey: doc.scopeKey,
      target: doc.originalFileName,
      detail: '「지운 자료」에서 완전히 지움',
    })
    documents.splice(documents.indexOf(doc), 1)
    return new HttpResponse(null, { status: 204 })
  }),

  // POST /documents/:documentId/retry — failed/cancelled, 또는 옮기기 전 공간에서 빼지 못한 자료만 허용
  http.post('/api/v1/documents/:documentId/retry', ({ params }) => {
    const doc = findReadable(params.documentId)
    if (!doc) return notFound()
    // 옛 공간에서 빼는 일은 그 공간을 관리하는 사람이 한다(서버와 같다).
    const left = leftSpaceOf(doc)
    const removesPending = Boolean(left) && canManageSpace(left)
    const managesDocument = canManageSpace(doc.scopeKey)
    if (!removesPending && !managesDocument) return forbidden()
    const busy = documentBusyError(doc)
    if (busy) return busy
    const retryable = doc.status === 'failed' || doc.status === 'cancelled'
    if (left && !removesPending && !retryable) {
      return mockError(403, 'FORBIDDEN', '옮기기 전 공간의 위키에서 이 자료를 빼는 일은 그 공간의 관리자나 최고관리자만 할 수 있습니다.')
    }
    // 표시는 빼는 작업이 끝날 때 풀린다(aiJob 목의 advanceJob). 자료도 실패했으면 이어서 함께 다시 한다.
    if (removesPending) {
      const jobId = createJob({ ...doc, scopeKey: left }, { changeType: 'document_removed' })
      if (!retryable || !managesDocument) {
        return HttpResponse.json({ jobId, documentId: doc.documentId, status: 'waiting' }, { status: 202 })
      }
    }
    if (!retryable) {
      return mockError(409, 'DOCUMENT_NOT_RETRYABLE', 'failed 또는 cancelled 상태만 재처리할 수 있습니다.')
    }
    doc.status = 'parsing'
    doc.failureReason = null
    // 빼지 못한 공간으로 되돌려 옮겼다가 실패했으면 그 공간에 남은 옛 본문을 바꾼다.
    const movedBack = doc.pendingRemovalScopeKey === doc.scopeKey
    const jobId = createJob(doc, { changeType: movedBack ? 'document_replaced' : 'document_added' })
    return HttpResponse.json({ jobId, documentId: doc.documentId, status: doc.status }, { status: 202 })
  }),

  // ── 원본문서 카테고리 ──────────────────────────────────────────
  // documentCount 는 지울 수 있는지(아래 DELETE)와 같은 기준으로 센다.
  http.get('/api/v1/document-categories', ({ request }) => {
    const scopeKey = new URL(request.url).searchParams.get('scopeKey')
    // 공간을 정하지 않으면 볼 수 있는 모든 공간의 카테고리를 준다.
    if (!scopeKey) {
      return HttpResponse.json({ items: documentCategories.filter((item) => canReadSpace(item.scopeKey)).map(withDocumentCount) })
    }
    if (!canReadSpace(scopeKey)) return forbidden()
    return HttpResponse.json({ items: documentCategories.filter((item) => item.scopeKey === scopeKey).map(withDocumentCount) })
  }),

  http.post('/api/v1/document-categories', async ({ request }) => {
    const body = await request.json()
    if (!canManageSpace(body.scopeKey)) return forbidden()
    const duplicate = documentCategories.some((c) => c.scopeKey === body.scopeKey && c.name === body.name)
    if (duplicate) {
      return mockError(409, 'DOCUMENT_CATEGORY_NAME_DUPLICATED', '같은 공간에 동일한 이름의 카테고리가 있습니다.')
    }
    const category = {
      documentCategoryId: issueCategoryId(),
      scopeKey: body.scopeKey,
      name: body.name,
      description: body.description ?? '',
    }
    documentCategories.push(category)
    return HttpResponse.json(withDocumentCount(category), { status: 201 })
  }),

  http.patch('/api/v1/document-categories/:categoryId', async ({ request, params }) => {
    const category = findDocumentCategoryById(params.categoryId)
    if (!category) return mockError(404, 'CATEGORY_NOT_FOUND', '존재하지 않는 카테고리입니다.')
    if (!canManageSpace(category.scopeKey)) return forbidden()
    const body = await request.json()
    if (category.name === ADMIN_INSTRUCTION_CATEGORY && body.name !== undefined && body.name !== category.name) {
      return reservedCategory()
    }
    if (body.name !== undefined) category.name = body.name
    if (body.description !== undefined) category.description = body.description
    return HttpResponse.json(withDocumentCount(category))
  }),

  http.delete('/api/v1/document-categories/:categoryId', ({ params }) => {
    const index = documentCategories.findIndex((c) => c.documentCategoryId === params.categoryId)
    if (index === -1) {
      return mockError(404, 'CATEGORY_NOT_FOUND', '존재하지 않는 카테고리입니다.')
    }
    if (documentCategories[index].name === ADMIN_INSTRUCTION_CATEGORY) return reservedCategory()
    if (withDocumentCount(documentCategories[index]).documentCount > 0) {
      return mockError(409, 'CATEGORY_IN_USE', '문서에서 사용 중인 카테고리입니다.')
    }
    documentCategories.splice(index, 1)
    return new HttpResponse(null, { status: 204 })
  }),
]

// AI 작업(GET /ai-jobs/:jobId, POST .../cancel) 핸들러는 mocks/handlers/aiJob.js 로 옮겼다.
// 폴링할 때마다 진행 상태가 조금씩 전진하는 동작이 필요해서 문서 핸들러와 분리했다.
