import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync, mkdtempSync, writeFileSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { matrix, report, grade, usage } from './bench.mjs'

test('세 조건과 두 과제가 반복마다 한 번씩 포함된다', () => {
  const keys = matrix(3)
  assert.equal(new Set(keys).size, 18)
  assert.equal(keys.length, 18)
  assert.throws(() => matrix(0))
})
test('과거 결과를 재집계하고 누락·중복을 거부한다', () => {
  const rows = JSON.parse(
    readFileSync(new URL('baseline.json', import.meta.url)),
  )
  const text = report(rows, 3)
  for (const value of ['1081695', '819508', '713353', '35/36', '56.5'])
    assert.ok(text.includes(value))
  assert.throws(() => report(rows.slice(1), 3))
  assert.throws(() => report([...rows.slice(1), rows[1]], 3))
})
test('실패한 실행은 토큰 0으로 집계하지 않는다', () => {
  assert.throws(() => usage('{"type":"turn.failed"}'))
})
for (const [task, count] of [
  ['a', 622],
  ['i', 87],
]) {
  test(task + ' 기준 구현과 잘못된 구현을 구분한다', () => {
    const dir = mkdtempSync(join(tmpdir(), 'policy-'))
    try {
      for (const file of ['policy.mjs', 'policy.test.mjs'])
        writeFileSync(
          join(dir, file),
          readFileSync(
            new URL('fixtures/' + task + '/' + file, import.meta.url),
          ),
        )
      const good = grade(dir, task)
      assert.equal(good.passed, count)
      assert.equal(good.detected, 6)
      writeFileSync(
        join(dir, 'policy.mjs'),
        'export const visible=()=>[], actions=()=>({}), accepts=()=>true',
      )
      const bad = grade(dir, task)
      assert.ok(bad.passed < count)
      assert.equal(bad.tests, false)
      assert.equal(bad.detected, null)
    } finally {
      rmSync(dir, { recursive: true, force: true })
    }
  })
}
test('셸 완료와 캐시 입력을 중복 집계하지 않는다', () => {
  const log = [
    { type: 'item.started', item: { type: 'command_execution' } },
    { type: 'item.completed', item: { type: 'command_execution' } },
    {
      type: 'turn.completed',
      usage: { input_tokens: 100, cached_input_tokens: 70, output_tokens: 20 },
    },
  ]
    .map((e) => JSON.stringify(e))
    .join('\n')
  assert.deepEqual(usage(log), {
    calls: 1,
    input: 100,
    uncached: 30,
    output: 20,
  })
})

import { checkpoint, failure } from './checkpoint.mjs'
import { mutationResult } from './bench.mjs'

test('완료된 행만 복구하고 설정 변경, 순서 오류, 손상을 차단한다', () => {
  const dir = mkdtempSync(join(tmpdir(), 'resume-'))
  try {
    const cfg = { model: 'test', keys: ['Na1', 'Ci1'], source: 'x' }
    const c = checkpoint(dir, cfg, false)
    c.event('Na1', 'start')
    const row = {
      key: 'Na1',
      seconds: 3,
      scope: true,
      tests: true,
      detected: 6,
      passed: 622,
      total: 622,
      calls: 2,
      input: 30,
      output: 2,
      uncached: 12,
    }
    c.save([row])
    c.event('Ci1', 'failed', { reason: 'timeout' })
    assert.deepEqual(checkpoint(dir, cfg, true).rows, [row])
    assert.throws(() => checkpoint(dir, { ...cfg, source: 'y' }, true))
    assert.throws(() => c.save([row, row]))
    writeFileSync(join(dir, 'results.json'), '[{}]')
    assert.throws(() => checkpoint(dir, cfg, true))
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
})
test('오류 로그에 원문과 비밀값을 남기지 않는다', () => {
  const r = failure({
    status: 1,
    stdout: '{"type":"turn.failed","error":{"message":"usage limit SECRET"}}',
  })
  assert.equal(r.reason, 'quota')
  assert.ok(!JSON.stringify(r).includes('SECRET'))
})
test('실행 오류와 살아남은 변이를 구분한다', () => {
  assert.equal(
    mutationResult({ status: 1, stdout: "not ok 1\n  code: 'ERR_ASSERTION'" }),
    'detected',
  )
  assert.equal(
    mutationResult({ status: 1, stdout: 'TypeError: AssertionError' }),
    'error',
  )
  assert.equal(mutationResult({ status: 0, stdout: '# pass 2' }), 'missed')
})

import { execFileSync, spawnSync } from 'node:child_process'
import { mkdirSync, cpSync, existsSync } from 'node:fs'
test(
  '실제 실행 경로에서 모의 CLI가 실패하면 완료한 과제를 건너뛰고 재개한다',
  { skip: process.platform === 'win32' },
  () => {
    const cwd = mkdtempSync(join(tmpdir(), 'ajt-resume-'))
    try {
      const dir = join(cwd, 'eval/coding-agent')
      cpSync(import.meta.dirname, dir, { recursive: true })
      for (const name of ['', 'frontend', 'backend', 'ai']) {
        mkdirSync(join(cwd, name), { recursive: true })
        writeFileSync(join(cwd, name, 'AGENTS.md'), 'test')
        writeFileSync(join(cwd, name, 'README.md'), 'test')
      }
      const git = (...args) => execFileSync('git', args, { cwd })
      git('init', '-q')
      git('add', '.')
      git(
        '-c',
        'user.name=test',
        '-c',
        'user.email=test@example.org',
        '-c',
        'commit.gpgsign=false',
        '-c',
        'core.hooksPath=/dev/null',
        'commit',
        '-qm',
        'fixture',
      )
      writeFileSync(
        join(cwd, 'codex'),
        `#!${process.execPath}
 const fs=require('node:fs')
 if(process.argv[2]==='--version'){console.log('mock');process.exit(0)}
 const key=require('node:path').basename(process.cwd())
 const marker=__dirname+'/failed'
 if(key==='Ci1'&&!fs.existsSync(marker)){
 fs.writeFileSync(marker,'1')
 console.error('usage limit SECRET')
 process.exit(1)
 }
 fs.cpSync(__dirname+'/eval/coding-agent/fixtures/'+key[1],'frontend/src/shared/lib',{recursive:true})
 console.log(JSON.stringify({type:'turn.completed',usage:{input_tokens:1,cached_input_tokens:0,output_tokens:1}}))
 `,
        { mode: 0o755 },
      )
      const run = (...args) =>
        spawnSync(
          process.execPath,
          [
            join(dir, 'run.mjs'),
            '--live',
            '--model',
            'mock',
            '--repeat',
            '1',
            ...args,
          ],
          {
            cwd,
            encoding: 'utf8',
            env: { PATH: cwd + ':/usr/bin:/bin', TMPDIR: cwd },
          },
        )
      const first = run()
      assert.match(first.stderr, /quota/)
      assert.equal(first.status, 1)
      const dest = first.stdout.split('\n')[0]
      assert.ok(dest.startsWith(cwd))
      assert.equal(existsSync(join(dest, 'report.md')), false)
      const second = run('--resume', dest)
      assert.equal(second.status, 0, second.stderr)
      const events = readFileSync(join(dest, 'events.jsonl'), 'utf8')
      assert.ok(!events.includes('SECRET'))
      const log = events.trim().split('\n').map(JSON.parse)
      assert.deepEqual(
        log.filter((e) => e.state === 'start').map((e) => e.key),
        ['Na1', 'Ci1', 'Ci1', 'Da1', 'Ni1', 'Ca1', 'Di1'],
      )
      assert.equal(log.find((e) => e.state === 'failed').reason, 'quota')
      assert.equal(
        JSON.parse(readFileSync(join(dest, 'results.json'))).length,
        6,
      )
    } finally {
      rmSync(cwd, { recursive: true, force: true })
    }
  },
)

test('실제 18회 기록에서 구현 통과와 변이 누락을 따로 집계한다', () => {
  const rows = JSON.parse(
    readFileSync(new URL('runs/2026-12-26/results.json', import.meta.url)),
  )
  const text = report(rows, 3)
  assert.ok(text.includes('|D|6/6|24|694320|88894|9442|43.5|33/36|'))
  assert.deepEqual(
    rows.filter((r) => r.key.startsWith('Di')).map((r) => r.missed),
    [['fraction'], ['fraction'], ['fraction']],
  )
})
