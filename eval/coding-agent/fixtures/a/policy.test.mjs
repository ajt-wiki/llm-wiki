import assert from 'node:assert/strict'
import test from 'node:test'
import { visible } from './policy.mjs'

const employee = Object.freeze({
  id: '01',
  superAdmin: false,
  memberScopes: Object.freeze(['A', 'B']),
  managedScopes: Object.freeze(['B']),
})
const admin = Object.freeze({ ...employee, superAdmin: true })

function row(kind, status, scope = 'A', ownerId = '1') {
  const id = [kind, status, scope, ownerId].join('-')
  return Object.freeze({ id, kind, status, scope, ownerId, title: id })
}

function check(viewer, rows, expected) {
  const result = visible(viewer, Object.freeze(rows))
  assert.equal(result.length, expected.length)
  expected.forEach((index, i) => assert.strictEqual(result[i], rows[index]))
}

test('공개·가입 공간의 원본 행과 순서, 중복을 유지한다', () => {
  const doc = row('doc', 'APPROVED', 'ALL')
  const rows = [
    doc,
    row('wiki', 'APPLIED', 'C'),
    row('schedule', 'APPROVED'),
    row('doc', 'APPROVED', 'C'),
    row('wiki', 'APPLIED', 'B'),
    doc,
    row('schedule', 'APPROVED', 'C'),
  ]
  for (const viewer of [employee, admin]) check(viewer, rows, [0, 2, 4, 5])
})

for (const status of ['PENDING', 'REJECTED']) {
  test(status + ' 문서는 작성자와 해당 공간 관리자만 본다', () => {
    const rows = [
      row('doc', status),
      row('doc', status, 'A', '01'),
      row('doc', status, 'B'),
      row('doc', status, 'ALL'),
      row('doc', status, 'ALL', '01'),
      row('doc', status, 'C'),
    ]
    check(employee, rows, [1, 2, 4])
    check(admin, rows, [1, 2, 3, 4])
  })
}

test('일정 초안은 공간별 관리 권한이 필요하다', () => {
  const rows = ['A', 'B', 'ALL', 'C'].map((scope) =>
    row('schedule', 'DRAFT', scope, '01'),
  )
  check(employee, rows, [1])
  check(admin, rows, [1, 2])
})

test('개인 일정은 공간과 무관하게 본인의 승인 건만 본다', () => {
  const rows = [
    row('personal', 'APPROVED', 'C', '01'),
    row('personal', 'APPROVED', 'B'),
    row('personal', 'APPROVED', 'ALL'),
    row('personal', 'DRAFT', 'A', '01'),
  ]
  for (const viewer of [employee, admin]) check(viewer, rows, [0])
})

test('관리자 본인도 미반영 위키, 일정 원본, 미지의 종류와 상태는 볼 수 없다', () => {
  const rows = [
    ['wiki', 'PROCESSING'],
    ['wiki', 'FAILED'],
    ['wiki', 'APPROVED'],
    ['scheduleSource', 'RAW'],
    ['scheduleSource', 'PARSED'],
    ['unknown', 'APPROVED'],
    ['doc', 'UNKNOWN'],
    ['schedule', 'PENDING'],
  ].map(([kind, status]) => row(kind, status, 'ALL', '01'))
  check(admin, rows, [])
})
