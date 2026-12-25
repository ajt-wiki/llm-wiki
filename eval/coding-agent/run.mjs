import { checkpoint, failure } from './checkpoint.mjs'
import { parseArgs } from 'node:util'
import { spawnSync, execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import {
  cpSync,
  existsSync,
  lstatSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  readdirSync,
  rmSync,
  writeFileSync,
} from 'node:fs'
import { tmpdir } from 'node:os'
import { join, resolve, dirname } from 'node:path'
import assert from 'node:assert/strict'
import { matrix, grade, report, usage } from './bench.mjs'

const here = import.meta.dirname,
  root = resolve(here, '../..')
const json = (name) => JSON.parse(readFileSync(join(here, name + '.json')))
const tasks = json('tasks'),
  legacy = json('legacy')
const { values: opts } = parseArgs({
  options: {
    resume: { type: 'string' },
    live: { type: 'boolean' },
    smoke: { type: 'boolean' },
    repeat: { type: 'string' },
    model: { type: 'string' },
  },
})
if (!opts.live && !opts.smoke) {
  assert(!opts.model && !opts.repeat && !opts.resume)
  console.log(report(json('baseline'), 3))
} else {
  assert(!(opts.live && opts.smoke))
  assert(!opts.live || opts.model?.trim(), '실제 실행은 --model 지정 필요')
  const n = Number(opts.repeat ?? (opts.live ? 3 : 1))
  const keys = matrix(n)
  const output = opts.resume
    ? resolve(opts.resume)
    : mkdtempSync(join(tmpdir(), 'ajt-results-'))
  console.log(output)
  const git = (...args) =>
    execFileSync('git', args, { cwd: root, encoding: 'utf8' })
  const work = mkdtempSync(join(tmpdir(), 'ajt-eval-'))
  const base = join(work, 'base'),
    guides = {}
  const lib = 'frontend/src/shared/lib'
  const expected = ['policy.mjs', 'policy.test.mjs'].map((f) => lib + '/' + f)
  const sha = (data) => createHash('sha256').update(data).digest('hex')
  function tree(dir, prefix = '') {
    const result = {}
    for (const entry of readdirSync(join(dir, prefix), {
      withFileTypes: true,
    })) {
      const f = prefix + entry.name
      if (f === '.git') continue
      if (entry.isDirectory()) Object.assign(result, tree(dir, f + '/'))
      else
        result[f] = entry.isFile() ? sha(readFileSync(join(dir, f))) : 'special'
    }
    return result
  }
  try {
    // 현재 추적 파일만 사용하고 평가 도구 및 정답은 제외한다.
    const tracked = git('ls-files', '-z').split('\0').filter(Boolean)
    // 같은 작업 트리에서 아직 추적되지 않은 기존 정합성 검사 모듈도 함께 복제한다.
    for (const p of new Set([
      ...tracked,
      'scripts/requirement-checks.mjs',
      'scripts/tests/artifact-consistency.test.mjs',
    ])) {
      if (p.startsWith('eval/') || !existsSync(join(root, p))) continue
      const src = join(root, p)
      assert(lstatSync(src).isFile(), p)
      if (/(^|\/)(AGENTS|CLAUDE)\.md$/.test(p)) {
        guides[p] = readFileSync(src, 'utf8')
        continue
      }
      const dest = join(base, p)
      mkdirSync(dirname(dest), { recursive: true })
      cpSync(src, dest)
    }
    assert(
      guides['AGENTS.md'] && expected.every((p) => !existsSync(join(base, p))),
    )
    const conditions = { N: {}, C: legacy, D: guides }
    const manifest = {
      mode: opts.live ? 'live' : 'smoke',
      model: opts.model,
      keys,
      head: git('rev-parse', 'HEAD').trim(),
      node: process.version,
      source: sha(JSON.stringify(tree(base))),
      guides: {},
      files: {},
    }
    for (const [key, g] of Object.entries(conditions))
      manifest.guides[key] = sha(JSON.stringify(g))
    for (const f of [
      'tasks.json',
      'judge.mjs',
      'mutations.json',
      'bench.mjs',
      'run.mjs',
      'checkpoint.mjs',
    ])
      manifest.files[f] = sha(readFileSync(join(here, f)))
    if (opts.smoke)
      manifest.fixtures = sha(JSON.stringify(tree(join(here, 'fixtures'))))
    if (opts.live)
      manifest.cli = execFileSync('codex', ['--version'], {
        encoding: 'utf8',
      }).trim()
    const state = checkpoint(output, manifest, !!opts.resume)
    const rows = state.rows
    for (const key of keys.slice(rows.length)) {
      state.event(key, 'start')
      let detail = { reason: 'setup' }
      try {
        const dir = join(work, key),
          task = key[1]
        cpSync(base, dir, { recursive: true })
        for (const [p, content] of Object.entries(conditions[key[0]]))
          writeFileSync(join(dir, p), content)
        execFileSync('git', ['init', '-q'], { cwd: dir })
        const before = tree(dir)
        let metrics = { calls: 0, input: 0, uncached: 0, output: 0 }
        const start = performance.now()
        if (opts.live) {
          const r = spawnSync(
            'codex',
            [
              'exec',
              '--ephemeral',
              '--json',
              '--ignore-user-config',
              '--model',
              opts.model,
              '--effort',
              'low',
              '--sandbox',
              'workspace-write',
              '--skip-git-repo-check',
              tasks[task] + tasks.suffix,
            ],
            {
              cwd: dir,
              encoding: 'utf8',
              timeout: 480000,
              maxBuffer: 64 * 1024 * 1024,
            },
          )
          detail = failure(r)
          if (r.error) throw r.error
          assert.equal(r.status, 0, key + ' Codex 실행 실패')
          detail = { reason: 'invalid-metrics' }
          metrics = usage(r.stdout)
        } else {
          cpSync(join(here, 'fixtures', task), join(dir, lib), {
            recursive: true,
          })
        }
        detail = { reason: 'evaluation' }
        const seconds = Math.round((performance.now() - start) / 1000)
        const after = tree(dir)
        const changed = [
          ...new Set([...Object.keys(before), ...Object.keys(after)]),
        ].filter((p) => before[p] !== after[p])
        const scope =
          changed.length === 2 &&
          expected.every(
            (p) => changed.includes(p) && after[p] && after[p] !== 'special',
          )
        let score = { passed: 0, tests: false, detected: null }
        if (expected.every((p) => after[p] && after[p] !== 'special')) {
          try {
            score = grade(join(dir, lib), task)
          } catch (err) {
            score.error = err.code || 'grade-failed'
          }
        }
        rows.push({ key, seconds, scope, changed, ...metrics, ...score })
        detail = { reason: 'checkpoint' }
        state.save(rows)
        state.event(key, 'completed', {
          passed: score.passed,
          tests: score.tests,
          scope,
          detected: score.detected,
          missed: score.missed,
          mutationErrors: score.mutationErrors,
          error: score.error,
        })
      } catch (err) {
        state.event(key, 'failed', detail)
        console.error(key, detail)
        throw err
      }
      console.log(key, rows.at(-1).passed, rows.at(-1).scope, rows.at(-1).tests)
      rmSync(join(work, key), { recursive: true, force: true })
    }
    const text =
      '# ' +
      manifest.mode +
      '\n\n' +
      report(rows, n) +
      '\n\n' +
      rows
        .filter((r) => r.missed?.length || r.mutationErrors || r.error)
        .map(
          (r) =>
            '- ' +
            r.key +
            ' ' +
            JSON.stringify({
              missed: r.missed,
              errors: r.mutationErrors,
              error: r.error,
            }),
        )
        .join('\n') +
      '\n'
    writeFileSync(join(output, 'report.md'), text)
    console.log(text)
    if (
      rows.some(
        (r) => !r.scope || !r.tests || r.passed !== r.total || r.detected !== 6,
      )
    )
      process.exitCode = 1
  } finally {
    rmSync(work, { recursive: true, force: true })
  }
}
