import { useQuery } from '@tanstack/react-query'
import { qk } from '@/shared/api/queryKeys'
import { fetchDocumentFile } from '../api'
import { previewKindOf } from './kind'

// 원본 문서 미리보기의 데이터 원본을 한 곳으로 모은다.
// GET /api/v1/documents/:id/file 로 받은 실제 파일 바이트를 쓴다. 권한 검사는 서버가 하므로 403 이면 미리보기도 막힌다.
//
// 파일 blob 은 용량이 커서 캐시에 오래 두지 않는다(gcTime 1분, staleTime 5분).
// 같은 문서를 상세 화면과 모달에서 연달아 열 때 재요청만 막는 정도가 목적이다.
export function useDocumentPreview({
  documentId,
  contentHash,
  fileName,
  mimeType,
  enabled = true,
}) {
  const kind = previewKindOf(fileName, mimeType)
  const query = useQuery({
    queryKey: qk.documents.file(documentId, contentHash),
    queryFn: async () => (await fetchDocumentFile(documentId)).blob,
    enabled: enabled && Boolean(documentId),
    staleTime: 5 * 60 * 1000,
    gcTime: 60 * 1000,
    retry: 0,
  })

  return {
    kind,
    blob: query.data ?? null,
    isLoading: query.isLoading,
    error: query.error ?? null,
  }
}
