import apiClient from '@/api/client'

// ── Wiki 원본문서 ────────────────────────────────────────────────

// POST /api/v1/documents (multipart) — 202 { documentIds, scopeKey, status, approvalStatus, createdAt, jobId }
//
// documentCategoryId·scopeKey는 선택이다. 둘 다 없으면 확정 전 업로드이고, 분류는
// 이후 PATCH로 지정한다 — 하나만 보내면 400이다.
// 관리하는 공간에 올리면 AI가 바로 읽고 그 작업이 jobId다. 관리하지 않는 공간에 올리면
// approvalStatus가 pending이고 jobId는 null이다 — 공간 관리자가 승인해야 AI가 읽는다.
// onUploadProgress: axios 진행률 콜백(선택).
export async function uploadDocuments({ files, documentCategoryId, scopeKey, onUploadProgress }) {
  const form = new FormData()
  files.forEach((file) => form.append('files', file))
  if (documentCategoryId != null && scopeKey) {
    form.append('documentCategoryId', documentCategoryId)
    form.append('scopeKey', scopeKey)
  }
  const { data } = await apiClient.post('/documents', form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    onUploadProgress,
  })
  return data
}

// POST /api/v1/schedule-sources (multipart)
// 일정 원본은 문서 원본과 API 계약이 달라 파일별로 업로드한다.
export async function uploadScheduleSource({ file, visibilityType, scopeKeys, onUploadProgress }) {
  const form = new FormData()
  form.append('file', file)
  if (visibilityType) form.append('visibilityType', visibilityType)
  if (scopeKeys?.length) form.append('scopeKeys', scopeKeys.join(','))
  const { data } = await apiClient.post('/schedule-sources', form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    onUploadProgress,
  })
  return data
}

// GET /api/v1/documents — items: 문서 ID, 파일명, scopeKey, 카테고리, 상태, 업로드자, 업로드 시각
export async function fetchDocuments(filters = {}, config = {}) {
  const { data } = await apiClient.get('/documents', { ...config, params: filters })
  return {
    ...data,
    items: (data.items ?? []).map(normalizeDocument),
  }
}

// GET /api/v1/documents/:documentId — 메타데이터 + relatedWikis(반영 완료된 연결 Wiki만)
export async function fetchDocument(documentId) {
  const { data } = await apiClient.get(`/documents/${documentId}`)
  return normalizeDocument(data)
}

// PATCH /api/v1/documents/:documentId — 202 { jobId, status, reprocessJobs, document }
// 수정된 문서는 document 안에 있다. 공간을 옮기면 새 공간의 작업(jobId)과 옛 공간에서 빼는 작업
// (reprocessJobs)이 함께 오므로, 둘 다 jobs로 모아 지켜볼 수 있게 한다.
export async function updateDocument(documentId, { documentCategoryId, scopeKey }) {
  const { data } = await apiClient.patch(`/documents/${documentId}`, {
    documentCategoryId,
    scopeKey,
  })
  return {
    jobId: data?.jobId ?? null,
    status: data?.status ?? null,
    jobs: data?.reprocessJobs ?? [],
    document: data?.document ? normalizeDocument(data.document) : null,
  }
}

// GET /api/v1/documents/:documentId/file — blob. Content-Disposition에서 원본 파일명을 읽는다.
// versionNo를 주면 지난 버전의 파일을 받는다.
export async function fetchDocumentFile(documentId, versionNo) {
  const path = versionNo == null ? 'file' : `versions/${versionNo}/file`
  const response = await apiClient.get(`/documents/${documentId}/${path}`, { responseType: 'blob' })
  return { blob: response.data, fileName: parseContentDispositionFileName(response.headers) }
}

function parseContentDispositionFileName(headers) {
  const disposition = headers?.['content-disposition'] ?? ''
  const utf8Match = /filename\*\s*=\s*UTF-8''([^;]+)/i.exec(disposition)
  if (utf8Match) {
    try { return decodeURIComponent(utf8Match[1].trim()) } catch { return null }
  }
  const quotedMatch = /filename\s*=\s*"([^"]+)"/i.exec(disposition)
  if (quotedMatch) return quotedMatch[1]
  const plainMatch = /filename\s*=\s*([^;]+)/i.exec(disposition)
  return plainMatch?.[1]?.trim() || null
}

// PUT /api/v1/documents/:documentId/file (multipart, 필드명 file) — 202 { jobId, documentId, status }
export async function replaceDocumentFile(documentId, file, { onUploadProgress } = {}) {
  const form = new FormData()
  form.append('file', file)
  const { data } = await apiClient.put(`/documents/${documentId}/file`, form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    onUploadProgress,
  })
  return data
}

// GET /api/v1/documents/:documentId/versions — { keepAllVersions, keepCount, items }
// items는 최신순이고 맨 앞이 지금 버전(current=true)이다. fileRemoved면 기록만 있고 파일은 없다.
// keepCount는 회사 보관 설정이다. null이면 모두 보관한다.
export async function fetchDocumentVersions(documentId) {
  const { data } = await apiClient.get(`/documents/${documentId}/versions`)
  return data
}

// PUT /api/v1/documents/:documentId/version-retention — 204. 이 자료의 옛 버전은 보관 설정과 관계없이 모두 남긴다.
export async function changeKeepAllVersions(documentId, keepAll) {
  await apiClient.put(`/documents/${documentId}/version-retention`, { keepAll })
}

// GET /api/v1/version-retention — { keepCount, minimumAgeDays, stored: { count, bytes }, updatedByName, updatedAt }
export async function fetchVersionRetention() {
  const { data } = await apiClient.get('/version-retention')
  return data
}

// GET /api/v1/version-retention/preview?keepCount= — { count, bytes } 이 개수로 정하면 지울 파일
export async function fetchVersionRetentionPreview(keepCount) {
  const { data } = await apiClient.get('/version-retention/preview', { params: { keepCount } })
  return data
}

// PUT /api/v1/version-retention — keepCount가 null이면 모두 보관한다.
export async function changeVersionRetention(keepCount) {
  const { data } = await apiClient.put('/version-retention', { keepCount })
  return data
}

// POST /api/v1/documents/:documentId/versions/:versionNo/restore — 202 { jobId, documentId, status }
// 그 버전의 파일을 새 버전으로 다시 올린다. 기록은 지워지지 않는다.
export async function restoreDocumentVersion(documentId, versionNo) {
  const { data } = await apiClient.post(`/documents/${documentId}/versions/${versionNo}/restore`)
  return data
}

// GET /api/v1/documents/:documentId/similar?scopeKey= — 같은 자료로 보이는 문서(최대 5건)
//   match: same_file(내용이 같음) | same_name(버전 표시만 다름) | similar_name
export async function fetchSimilarDocuments(documentId, scopeKey) {
  const { data } = await apiClient.get(`/documents/${documentId}/similar`, { params: { scopeKey } })
  return data.items ?? []
}

// POST /api/v1/documents/:documentId/versions — 202 { jobId, documentId, status }
// 올린 문서(uploadedDocumentId)를 기존 문서의 새 버전으로 만든다. 올린 문서는 사라진다.
// 남이 올린 승인 전 문서를 합치는 것은 승인과 같아서 contentHash를 함께 보낸다.
export async function mergeDocumentAsVersion({ documentId, uploadedDocumentId, contentHash }) {
  const { data } = await apiClient.post(`/documents/${documentId}/versions`, {
    uploadedDocumentId,
    contentHash,
  })
  return data
}

// POST /api/v1/documents/:documentId/approve — 202 { documentId, approvalStatus, rejectionReason, jobId }
// 화면에서 본 파일의 contentHash를 함께 보낸다. 그사이 올린 사람이 파일을 바꿨으면 409 DOCUMENT_CHANGED다.
export async function approveDocument(documentId, contentHash) {
  const { data } = await apiClient.post(`/documents/${documentId}/approve`, { contentHash })
  return data
}

// POST /api/v1/documents/:documentId/reject — 200. 이유는 올린 사람에게 보인다.
export async function rejectDocument(documentId, reason) {
  const { data } = await apiClient.post(`/documents/${documentId}/reject`, { reason })
  return data
}

// DELETE /api/v1/documents/:documentId — 202
//   { deleted, reprocessRequired, jobId, scopeKey, status }
//   deleted=true(실패는 에러 응답). reprocessRequired=true면 Wiki 재처리 작업이 생성되고 jobId·status=waiting,
//   재처리할 내용이 없으면 reprocessRequired=false·jobId=null·status=skipped(정상). jobId=null을 실패로 보지 않는다.
export async function deleteDocument(documentId) {
  const { data } = await apiClient.delete(`/documents/${documentId}`)
  return data
}

// GET /api/v1/deleted-documents — 200 { items: [{ documentId, originalFileName, spaceName, deletedBy, deletedAt, purgeAt, … }] }
//   관리하는 공간에서 지운 자료. purgeAt 이 지나면 지난 버전까지 파일째 지워진다.
export async function fetchDeletedDocuments() {
  const { data } = await apiClient.get('/deleted-documents')
  return data
}

// POST /api/v1/deleted-documents/:documentId/restore — 202 { documentId, jobId, status }. AI 가 다시 읽는다.
export async function restoreDeletedDocument(documentId) {
  const { data } = await apiClient.post(`/deleted-documents/${documentId}/restore`)
  return data
}

// DELETE /api/v1/deleted-documents/:documentId — 204. 되돌릴 수 없다.
export async function eraseDeletedDocument(documentId) {
  await apiClient.delete(`/deleted-documents/${documentId}`)
}

// POST /api/v1/documents/:documentId/retry — 202 { jobId, documentId, status }. failed/cancelled만 가능.
export async function retryDocument(documentId) {
  const { data } = await apiClient.post(`/documents/${documentId}/retry`)
  return data
}

// ── 원본문서 카테고리 ────────────────────────────────────────────

// 계약(docs/api generate-postman-collections.mjs): 카테고리 목록·생성·수정 응답의 ID 필드는 `categoryId`.
// 컴포넌트는 문서 객체와 동일하게 `documentCategoryId`로 읽으므로, 여기서 별칭을 붙여 정규화한다.
function normalizeCategory(category) {
  if (!category) return category
  return { ...category, documentCategoryId: category.documentCategoryId ?? category.categoryId }
}

// GET /api/v1/document-categories?scopeKey=
export async function fetchDocumentCategories(scopeKey) {
  const { data } = await apiClient.get('/document-categories', { params: { scopeKey } })
  return (data.items ?? []).map(normalizeCategory)
}

// POST /api/v1/document-categories
export async function createDocumentCategory({ scopeKey, name, description }) {
  const { data } = await apiClient.post('/document-categories', { scopeKey, name, description })
  return normalizeCategory(data)
}

// PATCH /api/v1/document-categories/:categoryId — scopeKey는 보내지 않는다.
export async function updateDocumentCategory(categoryId, { name, description }) {
  const { data } = await apiClient.patch(`/document-categories/${categoryId}`, { name, description })
  return normalizeCategory(data)
}

// DELETE /api/v1/document-categories/:categoryId — 204
export async function deleteDocumentCategory(categoryId) {
  await apiClient.delete(`/document-categories/${categoryId}`)
}

// ── AI 작업 ──────────────────────────────────────────────────────

// GET /api/v1/ai-jobs — 작업 이력 목록(최신순). 요약 목록 화면이 회차별로 묶어 보여준다.
// 항목 모양은 단건 조회와 같다.
export async function fetchAiJobs({ page = 1, size = 20 } = {}, config = {}) {
  const { data } = await apiClient.get('/ai-jobs', { ...config, params: { page, size } })
  return data
}

// GET /api/v1/ai-jobs/:jobId
export async function fetchAiJob(jobId, config) {
  const { data } = await apiClient.get(`/ai-jobs/${jobId}`, config)
  return data
}

// POST /api/v1/ai-jobs — 202 { jobs: [{ jobId, scopeKey, status, documentIds }] }
// 확정된 문서들로 작업을 만들어 대기열에 넣는다(앞선 작업이 없으면 바로 시작된다). 공간이 섞여 있으면 서버가 공간별로
// 작업을 나누므로, 프론트가 미리 묶어 보낼 필요가 없다.
export async function createAiJob(documentIds) {
  const { data } = await apiClient.post('/ai-jobs', { documentIds })
  return data
}

// POST /api/v1/ai-jobs/:jobId/start — 202 { jobId, status: 'waiting' | 'processing' }
// 대기 작업은 서버가 순서대로 처리한다. 이 호출은 작업자를 깨우기만 하므로 여러 번 불러도 안전하다.
export async function startAiJob(jobId) {
  const { data } = await apiClient.post(`/ai-jobs/${jobId}/start`)
  return data
}

// POST /api/v1/ai-jobs/:jobId/cancel — 202 { jobId, status: 'cancelled' }
export async function cancelAiJob(jobId) {
  const { data } = await apiClient.post(`/ai-jobs/${jobId}/cancel`)
  return data
}

function normalizeDocument(document) {
  const category = document.category ?? null
  const documentCategoryId =
    document.documentCategoryId ?? category?.documentCategoryId ?? category?.categoryId ?? null
  return {
    ...document,
    // 공간과 카테고리를 아직 고르지 않은 자료도 서버에는 전체 공개(ALL) 자리에 놓여 있다.
    // 그대로 보여 주면 전체 공개로 올린 것처럼 읽힌다.
    scopeKey: documentCategoryId == null ? null : document.scopeKey,
    spaceName: documentCategoryId == null ? null : document.spaceName,
    documentCategoryId,
    documentCategoryName:
      document.documentCategoryName ??
      category?.name ??
      null,
    uploadedAt: document.uploadedAt ?? document.createdAt ?? null,
  }
}
