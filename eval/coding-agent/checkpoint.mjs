import assert from 'node:assert/strict'
import {
  appendFileSync,
  readFileSync,
  renameSync,
  writeFileSync,
} from 'node:fs'
import { join } from 'node:path'
import { randomUUID } from 'node:crypto'

export function failure(r) {
  const text =
    (r.stderr || '') +
    '\n' +
    (r.stdout || '')
      .split('\n')
      .filter((line) => /^\{"type":"(turn.failed|error)"/.test(line))
      .join('\n')
  const reason =
    r.error?.code ||
    (/usage limit|quota|rate limit|429/i.test(text)
      ? 'quota'
      : /unauthorized|authentication|401|login/i.test(text)
        ? 'auth'
        : /connection|network|stream disconnected/i.test(text)
          ? 'network'
          : 'cli')
  return { reason, status: r.status, signal: r.signal }
}

export function checkpoint(dir, manifest, resume) {
  const load = (name) => JSON.parse(readFileSync(join(dir, name), 'utf8'))
  function atomic(name, data) {
    const tmp = join(dir, randomUUID() + '.tmp')
    writeFileSync(tmp, JSON.stringify(data, null, 2) + '\n', {
      flag: 'wx',
      mode: 0o600,
      flush: true,
    })
    renameSync(tmp, join(dir, name))
  }
  function validate(rows) {
    assert(Array.isArray(rows))
    assert.deepEqual(
      rows.map((r) => r.key),
      manifest.keys.slice(0, rows.length),
      '실행 순서 또는 중복 확인 필요',
    )
    for (const r of rows) {
      for (const k of [
        'calls',
        'input',
        'output',
        'uncached',
        'passed',
        'seconds',
      ])
        assert(Number.isSafeInteger(r[k]) && r[k] >= 0, k)
      assert(
        r.uncached <= r.input &&
          typeof r.tests === 'boolean' &&
          typeof r.scope === 'boolean',
      )
      assert(
        r.detected === null ||
          (Number.isInteger(r.detected) && r.detected >= 0 && r.detected <= 6),
      )
      assert(
        r.total === undefined
          ? !r.tests && r.passed === 0
          : r.passed <= r.total,
      )
    }
  }
  if (resume) {
    assert.deepEqual(
      load('manifest.json'),
      JSON.parse(JSON.stringify(manifest)),
      '실험 설정이나 소스가 달라 재개할 수 없습니다',
    )
  } else {
    atomic('results.json', [])
    atomic('manifest.json', manifest)
  }
  const rows = load('results.json')
  validate(rows)
  return {
    rows,
    save(data) {
      validate(data)
      atomic('results.json', data)
    },
    event(key, state, detail = {}) {
      appendFileSync(
        join(dir, 'events.jsonl'),
        JSON.stringify({
          time: new Date().toISOString(),
          key,
          state,
          ...detail,
        }) + '\n',
        { mode: 0o600 },
      )
    },
  }
}
