import { QueryClient } from '@tanstack/react-query'
import { describe, expect, it } from 'vitest'
import { qk } from '@/shared/api/queryKeys'
import { pathAfterDeletion, storeChatReply } from './chatReply'

const reply = (changes) => ({ agentMessage: { wikiId: '1' }, updatedWiki: { wikiId: '1', title: '고친 제목' }, ...changes })

function clientWithTwoWikis() {
  const client = new QueryClient()
  client.setQueryData(qk.wikis.detail('1'), { wikiId: '1', title: '옛 제목' })
  client.setQueryData(qk.wikis.detail('2'), { wikiId: '2', title: '둘째' })
  client.setQueryData(qk.wikis.chat('2'), { pages: [], pageParams: [] })
  return client
}
const stale = (client, key) => client.getQueryState(key).isInvalidated

describe('관리자 대화의 답', () => {
  it('지시를 보낸 위키에만 고친 내용을 넣고, 다른 위키와 대화는 다시 받게 한다', () => {
    const client = clientWithTwoWikis()
    storeChatReply(client, '1', reply())
    expect(client.getQueryData(qk.wikis.detail('1')).title).toBe('고친 제목')
    expect(client.getQueryData(qk.wikis.detail('2')).title).toBe('둘째')
    expect(stale(client, qk.wikis.detail('1'))).toBe(false)
    expect(stale(client, qk.wikis.detail('2'))).toBe(true)
    expect(stale(client, qk.wikis.chat('2'))).toBe(true)
  })

  it('보던 위키가 지워졌으면 캐시에서도 걷어낸다', () => {
    const client = clientWithTwoWikis()
    storeChatReply(client, '1', reply({ updatedWiki: null }))
    expect(client.getQueryData(qk.wikis.detail('1'))).toBeUndefined()
  })

  it('합쳐졌으면 합쳐진 위키로, 그냥 지워졌으면 위키 첫 화면으로 간다', () => {
    expect(pathAfterDeletion(reply())).toBeNull()
    expect(pathAfterDeletion(reply({ updatedWiki: null, agentMessage: { wikiId: '2' } }))).toBe('/wiki/2')
    expect(pathAfterDeletion(reply({ updatedWiki: null, agentMessage: { wikiId: null } }))).toBe('/wiki')
  })
})
