// 백엔드는 질문·위키 고치기·일정 파일 읽기를 한 요청 안에서 AI가 끝낼 때까지 붙잡고 있다.
// nginx가 그보다 먼저 끊으면 사용자는 504를 보고 다시 누르는데, 백엔드는 이미 일을 끝내 같은 일이 두 번 된다.
// 그래서 nginx가 기다리는 시간은 백엔드가 AI를 기다리는 가장 긴 시간보다 길어야 한다.
import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'

const nginx = readFileSync(new URL('./nginx.conf', import.meta.url), 'utf8')
const backend = readFileSync(new URL('../backend/src/main/resources/application.yml', import.meta.url), 'utf8')

const UNIT_SECONDS = { s: 1, m: 60, h: 3600 }
const seconds = (value) => {
  const [, amount, unit = 's'] = /^(\d+)([smh]?)$/.exec(value.trim())
  return Number(amount) * UNIT_SECONDS[unit]
}
const aiClient = readFileSync(
  new URL('../backend/src/main/java/com/ajt/backend/global/ai/client/AiClient.java', import.meta.url), 'utf8')
const backendDefault = (key) => seconds(new RegExp(`\\b${key}: \\$\\{[A-Z_]+:([^}]+)\\}`).exec(backend)[1])
const apiBlock = /location \/api\/ \{([\s\S]*?)\n {4}\}/.exec(nginx)[1]
const nginxSetting = (name) => {
  const match = new RegExp(`\\b${name}\\s+([^;]+);`).exec(apiBlock)
  return match ? seconds(match[1]) : 60 // nginx 기본값은 60초다.
}

describe('nginx /api/ 프록시', () => {
  const aiRead = backendDefault('read-timeout')
  const scheduleExtraction = backendDefault('schedule-extraction-read-timeout')
  // 위키 고치기는 AI가 큰 문서를 다 쓸 때까지 기다린다.
  const wikiEdit = Number(/WIKI_TIME_LIMIT = Duration\.ofMinutes\((\d+)\)/.exec(aiClient)[1]) * 60
  // 질문은 AI를 한 번 더 부를 수 있고(QuestionAskService), 일정 파일은 읽기와 일정 찾기를 이어서 부른다.
  const longestBackendWait = Math.max(aiRead * 2, aiRead + scheduleExtraction, wikiEdit)

  it('백엔드가 AI를 기다리는 동안 먼저 끊지 않는다', () => {
    expect(nginxSetting('proxy_read_timeout')).toBeGreaterThan(longestBackendWait)
  })

  it('요청을 넘기는 쪽 제한도 같이 늘려 둔다', () => {
    expect(nginxSetting('proxy_send_timeout')).toBeGreaterThan(longestBackendWait)
  })
})

// nginx의 기본 파일 목록(mime.types)에는 .mjs가 없어 application/octet-stream으로 나간다. 브라우저는 자바스크립트가
// 아닌 모듈을 실행하지 않아 PDF 미리보기의 작업 파일(pdf.worker.min-*.mjs)이 막힌다.
describe('nginx 정적 파일', () => {
  it('.mjs를 자바스크립트로 보낸다', () => {
    const block = /location ~ ([^\s]+) \{([\s\S]*?)\n {4}\}/.exec(nginx)
    expect('/assets/pdf.worker.min-qwK7q_zL.mjs').toMatch(new RegExp(block[1]))
    expect('/assets/index-abc.js').not.toMatch(new RegExp(block[1]))
    expect(block[2]).toMatch(/types \{ \}/)
    expect(block[2]).toMatch(/default_type text\/javascript;/)
    expect(block[2]).toMatch(/max-age=31536000/)
  })
})
