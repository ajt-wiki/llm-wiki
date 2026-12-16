import { beforeEach, describe, expect, it, vi } from 'vitest'
import apiClient from '@/api/client'
import { fetchDocumentFile, fetchSimilarDocuments, mergeDocumentAsVersion } from './api'

vi.mock('@/api/client', () => ({ default: { get: vi.fn(), post: vi.fn() } }))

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
    await expect(fetchSimilarDocuments('15', 'D1')).resolves.toEqual([{ documentId: '3' }])
    expect(apiClient.get).toHaveBeenCalledWith('/documents/15/similar', { params: { scopeKey: 'D1' } })
  })

  it('남길 자료의 주소로 보내고 올린 자료는 본문에 담는다', async () => {
    // 둘이 바뀌면 원래 있던 자료가 사라진다.
    apiClient.post.mockResolvedValue({ data: { jobId: '42' } })
    await mergeDocumentAsVersion({ documentId: '3', uploadedDocumentId: '15' })
    expect(apiClient.post).toHaveBeenCalledWith('/documents/3/versions', { uploadedDocumentId: '15' })
  })
})
