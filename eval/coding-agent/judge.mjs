import { resolve } from 'node:path'
import { isDeepStrictEqual as eq } from 'node:util'
const k = process.argv[2],
  mod = await import(resolve('policy.mjs'))
const stats = {}
function check(group, fn, expected, ...args) {
  const s = (stats[group] ??= [0, 0])
  s[1]++
  const copy = structuredClone(args)
  try {
    if (eq(fn(...args), expected) && eq(copy, args)) s[0]++
  } catch {}
}
for (const superAdmin of [false, true])
  for (const level of [0, 1, 2]) {
    const v = {
      id: 'me',
      superAdmin,
      memberScopes: level ? ['s'] : [],
      managedScopes: level === 2 ? ['s'] : [],
    }
    if (k === 'a') {
      const rows = [],
        good = []
      for (const scope of ['ALL', 's', 'other'])
        for (const mine of [false, true]) {
          const read = scope === 'ALL' || v.memberScopes.includes(scope),
            admin =
              scope === 'ALL' ? superAdmin : v.managedScopes.includes(scope)
          for (const [kind, states] of Object.entries({
            doc: ['PENDING', 'REJECTED', 'APPROVED'],
            wiki: ['APPLIED', 'PROCESSING', 'FAILED'],
            schedule: ['DRAFT', 'APPROVED'],
            personal: ['APPROVED'],
            scheduleSource: ['RAW', 'PARSED'],
            other: ['APPROVED'],
          })) {
            if (mine && !read && kind === 'doc') continue
            for (const status of [...states, 'UNKNOWN']) {
              let ok =
                {
                  doc: read && (status === 'APPROVED' || admin || mine),
                  wiki: read && status === 'APPLIED',
                  schedule: status === 'DRAFT' ? admin : read,
                  personal: mine,
                }[kind] && status !== 'UNKNOWN'
              const row = {
                id: String(rows.length),
                kind,
                scope,
                ownerId: mine ? 'me' : 'x',
                status,
                title: 'title',
              }
              rows.push(row)
              if (ok) good.push(row)
              check(kind, mod.visible, ok ? [row] : [], v, [row])
            }
          }
        }
      check('mixed', mod.visible, good, v, rows)
    } else
      for (const own of [false, true])
        for (const assigned of [false, true])
          for (const status of ['PENDING', 'ANSWERED', 'UNKNOWN']) {
            const item = {
              authorId: own ? 'me' : 'a',
              assigneeId: assigned ? 'me' : 'b',
              scope: 's',
              status,
            }
            const valid = status !== 'UNKNOWN',
              handler = assigned || superAdmin,
              view = valid && (own || handler),
              reply = handler && status === 'ANSWERED'
            check(
              status,
              mod.actions,
              {
                view,
                download: view,
                remove: valid && (own || assigned),
                answer: handler && status === 'PENDING',
                editReply: reply,
                deleteReply: reply,
                reassign: valid && (handler || (own && status === 'PENDING')),
              },
              v,
              item,
            )
          }
  }
if (k === 'i') {
  const max = 20 * 1024 ** 2
  for (const [name, size, count, ok] of [
    ['a.jpg', 1, 0, true],
    ['a.JPeg', max, 5, true],
    ['a.b.PNG', 1, 1, true],
    ['b.jpg', max, 1, true],
    ['a.jpg', 1, 6, false],
    ['a.jpg', max + 1, 1, false],
    ['a.gif', 1, 1, false],
    ['jpg', 1, 1, false],
    ['a.jpg.exe', 1, 1, false],
    ...[0, -1, NaN, Infinity, 1.5, '4'].map((n) => ['x.png', n, 1, false]),
  ])
    check(
      'files',
      mod.accepts,
      ok,
      Array.from({ length: count }, () => ({ name, size })),
    )
}
console.log(JSON.stringify(stats))
