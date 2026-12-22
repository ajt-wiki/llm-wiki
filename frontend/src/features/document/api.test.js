import { beforeEach, describe, expect, it, vi } from 'vitest'
import apiClient from '@/api/client'
import {
  approveDocument,
  fetchDocumentFile,
  fetchDocuments,
  fetchSimilarDocuments,
  mergeDocumentAsVersion,
  updateDocument,
  uploadDocuments,
} from './api'

vi.mock('@/api/client', () => ({ default: { get: vi.fn(), post: vi.fn(), patch: vi.fn() } }))

describe('fetchDocumentFile', () => {
  beforeEach(() => vi.clearAllMocks())
  it('UTF-8 filename*을 우선해 한글 원본 파일명을 보존한다', async () => {
    apiClient.get.mockResolvedValue({ data: new Blob(['document']), headers: { 'content-disposition': 'attachment; filename="15_ AI ____ __ __.pdf"; filename*=UTF-8\'\'15%EA%B8%B0%20AI%20%EC%8B%A4%EC%8A%B5%ED%8A%B9%EA%B0%95%20%EC%82%AC%EC%A0%84%20%EC%84%B8%ED%8C%85.pdf' } })
    await expect(fetchDocumentFile('15')).resolves.toMatchObject({ fileName: '15기 AI 실습특강 사전 세팅.pdf' })
  })

  it('버전 번호를 주면 지난 버전의 파일을 받는다', async () => {
    apiClient.get.mockResolvedValue({ data: new Blob(['old']), headers: {} })
    await fetchDocumentFile('15', 2)
    expect(apiClient.get).toHaveBeenCalledWith('/documents/15/versions/2/file', { responseType: 'blob' })
    await fetchDocumentFile('15')
    expect(apiClient.get).toHaveBeenLastCalledWith('/documents/15/file', { responseType: 'blob' })
  })
})

describe('비슷한 자료와 합치기', () => {
  beforeEach(() => vi.clearAllMocks())

  it('고른 공간에서 비슷한 자료를 찾는다', async () => {
    apiClient.get.mockResolvedValue({ data: { items: [{ documentId: '3' }] } })
    await expect(fetchSimilarDocuments('15', 'S1')).resolves.toEqual([{ documentId: '3' }])
    expect(apiClient.get).toHaveBeenCalledWith('/documents/15/similar', { params: { scopeKey: 'S1' } })
  })

  it('남길 자료의 주소로 보내고 올린 자료는 본문에 담는다', async () => {
    // 둘이 바뀌면 원래 있던 자료가 사라진다.
    apiClient.post.mockResolvedValue({ data: { jobId: '42' } })
    await mergeDocumentAsVersion({ documentId: '3', uploadedDocumentId: '15', contentHash: 'seen' })
    expect(apiClient.post).toHaveBeenCalledWith('/documents/3/versions', {
      uploadedDocumentId: '15',
      contentHash: 'seen',
    })
  })
})

describe('올리기와 승인', () => {
  beforeEach(() => vi.clearAllMocks())

  it('승인할 때 화면에서 본 파일의 해시를 보낸다', async () => {
    apiClient.post.mockResolvedValue({ data: { approvalStatus: 'approved' } })
    await approveDocument('15', 'seen')
    expect(apiClient.post).toHaveBeenCalledWith('/documents/15/approve', { contentHash: 'seen' })
  })

  it('공간과 카테고리는 둘 다 있을 때만 보낸다', async () => {
    apiClient.post.mockResolvedValue({ data: {} })
    const file = new File(['내용'], '규정.txt')
    await uploadDocuments({ files: [file], documentCategoryId: '1', scopeKey: 'S1' })
    expect([...apiClient.post.mock.lastCall[1].keys()]).toEqual(['files', 'documentCategoryId', 'scopeKey'])
    await uploadDocuments({ files: [file] })
    expect([...apiClient.post.mock.lastCall[1].keys()]).toEqual(['files'])
  })

  it('공간을 정하지 않은 자료를 전체 공개로 보여 주지 않는다', async () => {
    apiClient.get.mockResolvedValue({
      data: { items: [{ documentId: '1', scopeKey: 'ALL', spaceName: '전체 공개', documentCategoryId: null }] },
    })
    const { items } = await fetchDocuments()
    expect(items[0]).toMatchObject({ scopeKey: null, spaceName: null })
  })
})

describe('updateDocument', () => {
  beforeEach(() => vi.clearAllMocks())

  it('서버가 문서를 document 안에 담아 주므로 거기서 꺼내고, 작업은 따로 둔다', async () => {
    apiClient.patch.mockResolvedValue({
      data: {
        jobId: '42',
        status: 'waiting',
        reprocessJobs: [{ scopeKey: 'S1', jobId: '41' }],
        document: { documentId: '15', documentCategoryId: 3, documentCategoryName: '규정', scopeKey: 'S2' },
      },
    })

    const result = await updateDocument('15', { documentCategoryId: 3, scopeKey: 'S2' })

    expect(result).toMatchObject({
      jobId: '42',
      jobs: [{ jobId: '41' }],
      document: { documentId: '15', documentCategoryId: 3, documentCategoryName: '규정', scopeKey: 'S2' },
    })
  })
})
