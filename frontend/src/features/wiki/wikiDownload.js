import { fileErrorText } from '@/features/document/fileErrorText'
import { fetchWikiFile } from './api'

// 위키 한 쪽을 .md 파일로 내려받는다. 받지 못하면 까닭을 알린다 — 서버가 알려 준 까닭(4xx)이 있으면 그 말을 쓴다.
export async function downloadWikiFile(wiki, toast) {
  try {
    const { blob, fileName } = await fetchWikiFile(wiki.wikiId)
    const url = URL.createObjectURL(blob)
    const anchor = document.createElement('a')
    anchor.href = url
    anchor.download = fileName ?? `${wiki.title}.md`
    anchor.click()
    URL.revokeObjectURL(url)
  } catch (error) {
    toast.error(fileErrorText(error, { forbidden: '내려받을 권한이 없습니다.', fallback: '파일을 내려받지 못했습니다.' }))
  }
}
