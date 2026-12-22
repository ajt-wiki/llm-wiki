#!/usr/bin/env node
// 백엔드 시험 결과(JUnit XML)에서 건너뛴 시험이 있으면 실패한다.
// PostgreSQL 시험은 Docker 가 없으면 조용히 건너뛰므로, CI 에서 「통과」가 실제로 돌았다는 뜻이 되게 한다.
// 사용: node scripts/check-no-skipped-tests.mjs [backend/build/test-results/test]
import { readdirSync, readFileSync } from 'node:fs'
import { join } from 'node:path'

const dir = process.argv[2] ?? 'backend/build/test-results/test'
const files = readdirSync(dir).filter((name) => name.startsWith('TEST-') && name.endsWith('.xml'))
if (files.length === 0) {
  console.error(`시험 결과가 없습니다: ${dir}`)
  process.exit(1)
}

let total = 0
const skipped = []
for (const file of files) {
  const xml = readFileSync(join(dir, file), 'utf8')
  const suite = xml.match(/<testsuite\b[^>]*>/)?.[0] ?? ''
  const attr = (key) => Number(suite.match(new RegExp(`\\b${key}="(\\d+)"`))?.[1] ?? 0)
  total += attr('tests')
  if (attr('skipped') > 0) skipped.push(`${file.slice(5, -4)}: ${attr('skipped')}개`)
}

const concurrency = files.filter((name) => name.includes('.concurrency.'))
if (concurrency.length === 0) {
  console.error('동시성 시험(com.ajt.backend.concurrency) 결과가 없습니다.')
  process.exit(1)
}
if (skipped.length > 0) {
  console.error(`건너뛴 시험이 있습니다. Docker(PostgreSQL)가 없었는지 확인하세요:\n  ${skipped.join('\n  ')}`)
  process.exit(1)
}
console.log(`건너뛴 시험 없음: ${files.length}개 클래스, ${total}개 시험 (동시성 ${concurrency.length}개 클래스)`)
