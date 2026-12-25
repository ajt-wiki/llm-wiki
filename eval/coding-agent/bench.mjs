import { spawnSync } from 'node:child_process'
import {
  realpathSync,
  readFileSync,
  writeFileSync,
  mkdtempSync,
  rmSync,
  copyFileSync,
} from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import assert from 'node:assert/strict'

const mutations = JSON.parse(
  readFileSync(new URL('mutations.json', import.meta.url)),
)
export const totals = { a: 622, i: 87 }
export function matrix(n) {
  assert(Number.isSafeInteger(n) && n > 0 && n <= 100)
  return Array.from({ length: n }, (_, i) =>
    ['Na Ci Da Ni Ca Di', 'Ca Di Na Ci Da Ni', 'Da Ni Ca Di Na Ci'][i % 3]
      .split(' ')
      .map((k) => k + (i + 1)),
  ).flat()
}
export function usage(log) {
  const events = log
    .trim()
    .split('\n')
    .map((line) => JSON.parse(line))
  const last = events.at(-1)
  assert.equal(last.type, 'turn.completed', 'Codex 미완료')
  const {
    input_tokens: input,
    cached_input_tokens: cached,
    output_tokens: output,
  } = last.usage
  assert(
    [input, cached, output].every((n) => Number.isSafeInteger(n) && n >= 0) &&
      cached <= input,
  )
  return {
    calls: events.filter(
      (e) =>
        e.type === 'item.completed' && e.item?.type === 'command_execution',
    ).length,
    input,
    uncached: input - cached,
    output,
  }
}
function wrapper(task, name, condition) {
  const header = "import * as o from './orig.mjs';"
  if (task === 'a')
    return (
      header +
      `export function visible(v,rows){
 const a=o.visible(v,rows)
 if(!rows.some(r=>${condition}))return a
 return rows.filter(r=>{
 const included=a.some(x=>JSON.stringify(x)===JSON.stringify(r))
 return (${condition})?!included:included
 })}`
    )
  if (['max', 'fraction', 'empty'].includes(name))
    return (
      header +
      `export const actions=o.actions; export function accepts(f){return (${condition})?!o.accepts(f):o.accepts(f)}`
    )
  const field = { delete: 'remove', manager: 'view', transfer: 'reassign' }[
    name
  ]
  return (
    header +
    `export const accepts=o.accepts; export function actions(v,r){const a=o.actions(v,r);return (${condition})?{...a,${field}:!a.${field}}:a}`
  )
}
export function mutationResult(r) {
  if (r.status === 0 && /pass [1-9]/.test(r.stdout)) return 'missed'
  if (r.status === 1 && /^\s*code: ['"]?ERR_ASSERTION['"]?\s*$/m.test(r.stdout))
    return 'detected'
  return 'error'
}
export function grade(src, task) {
  const cwd = mkdtempSync(join(realpathSync(tmpdir()), 'judge-'))
  const judge = join(import.meta.dirname, 'judge.mjs')
  function run(...args) {
    const r = spawnSync(
      process.execPath,
      [
        '--permission',
        '--allow-fs-read=' + cwd,
        '--allow-fs-read=' + judge,
        ...args,
      ],
      { cwd, encoding: 'utf8', timeout: 10000, env: { NO_COLOR: '1' } },
    )
    if (r.error) throw r.error
    return r
  }
  try {
    const file = join(cwd, 'policy.mjs')
    copyFileSync(join(src, 'policy.mjs'), file)
    copyFileSync(join(src, 'policy.test.mjs'), join(cwd, 'policy.test.mjs'))
    const result = run(judge, task)
    assert.equal(result.status, 0, result.stderr.slice(0, 500))
    const groups = JSON.parse(result.stdout.trim().split('\n').at(-1))
    const sum = (i) => Object.values(groups).reduce((n, p) => n + p[i], 0)
    const score = {
      groups,
      passed: sum(0),
      total: sum(1),
      tests: false,
      detected: null,
    }
    assert.equal(score.total, totals[task])
    const test = () => run('--test-reporter=tap', 'policy.test.mjs')
    const first = test()
    if (first.status !== 0 || !/pass [1-9]/.test(first.stdout)) return score
    score.tests = true
    copyFileSync(file, join(cwd, 'orig.mjs'))
    score.detected = 0
    score.missed = []
    for (const [name, q] of Object.entries(mutations[task])) {
      writeFileSync(file, wrapper(task, name, q))
      const r = test()
      const verdict = mutationResult(r)
      if (verdict === 'detected') score.detected++
      else if (verdict === 'missed') score.missed.push(name)
      else (score.mutationErrors ??= []).push(name)
    }
    if (score.mutationErrors) score.detected = null
    return score
  } finally {
    rmSync(cwd, { recursive: true, force: true })
  }
}
export function report(rows, n) {
  assert.deepEqual(rows.map((r) => r.key).sort(), matrix(n).sort())
  const lines = [
    '|조건|성공|셸 호출|입력|비캐시 입력|출력|중앙값(초)|변이 검출|',
    '|---|---|---|---|---|---|---|---|',
  ]
  for (const key of ['N', 'C', 'D', 'Na', 'Ca', 'Da', 'Ni', 'Ci', 'Di']) {
    const group = rows.filter((r) => r.key.startsWith(key))
    const sum = (k) => group.reduce((a, r) => a + r[k], 0)
    const times = group.map((r) => r.seconds).sort((a, b) => a - b)
    const success = group.filter(
      (r) => r.scope && r.tests && r.passed === totals[r.key[1]],
    ).length
    const detected = group.every((r) => Number.isInteger(r.detected))
      ? sum('detected') + '/' + 6 * group.length
      : '미완료'
    lines.push(
      '|' +
        [
          key,
          success + '/' + group.length,
          ...['calls', 'input', 'uncached', 'output'].map(sum),
          (times[Math.floor((times.length - 1) / 2)] +
            times[Math.floor(times.length / 2)]) /
            2,
          detected,
        ].join('|') +
        '|',
    )
  }
  return lines.join('\n')
}
