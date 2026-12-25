import test from 'node:test'
import assert from 'node:assert/strict'
import { actions, accepts } from './policy.mjs'

const item = Object.freeze({ authorId: '01', assigneeId: '1', scope: 'team' })
const denied = {
  view: false,
  download: false,
  remove: false,
  answer: false,
  editReply: false,
  deleteReply: false,
  reassign: false,
}
const readable = { ...denied, view: true, download: true }
const author = { ...readable, remove: true }
const pendingAdmin = { ...readable, answer: true, reassign: true }
const answeredAdmin = {
  ...readable,
  editReply: true,
  deleteReply: true,
  reassign: true,
}
const pendingHandler = { ...pendingAdmin, remove: true }
const answeredHandler = { ...answeredAdmin, remove: true }

for (const [role, id, superAdmin, pending, answered] of [
  ['공간 관리자만', '2', false, denied, denied],
  ['작성자', '01', false, { ...author, reassign: true }, author],
  ['담당자', '1', false, pendingHandler, answeredHandler],
  ['최고관리자', '2', true, pendingAdmin, answeredAdmin],
  ['작성자 겸 최고관리자', '01', true, pendingHandler, answeredHandler],
  ['담당자 겸 최고관리자', '1', true, pendingHandler, answeredHandler],
]) {
  test(role, () => {
    const viewer = Object.freeze({
      id,
      superAdmin,
      managedScopes: Object.freeze(['team']),
    })
    for (const [status, expected] of Object.entries({
      PENDING: pending,
      ANSWERED: answered,
      UNKNOWN: denied,
    })) {
      assert.deepEqual(
        actions(viewer, Object.freeze({ ...item, status })),
        expected,
        status,
      )
    }
  })
}

test('작성자 겸 담당자는 공간 관리 권한 없이도 답변을 관리한다', () => {
  const viewer = { id: '01', superAdmin: false, managedScopes: [] }
  assert.deepEqual(
    actions(viewer, { ...item, assigneeId: '01', status: 'ANSWERED' }),
    answeredHandler,
  )
})

const limit = 20 * 1024 * 1024
const file = Object.freeze({ name: 'a.b.JpEg', size: limit })
test('첨부 생략, 허용 확장자, 파일당 및 전체 상한', () => {
  assert.equal(accepts([]), true)
  assert.equal(
    accepts([{ name: 'a.PNG', size: 1 }, { name: 'b.jPg', size: 1 }, file]),
    true,
  )
  assert.equal(accepts(Object.freeze(Array(5).fill(file))), true)
  assert.equal(accepts(Array(6).fill({ ...file, size: 1 })), false)
})

test('마지막 확장자만 검사한다', () => {
  for (const name of ['a.png.exe', 'a.gif', 'jpg', 'a.jpeg ', '', null]) {
    assert.equal(accepts([file, { name, size: 1 }]), false)
  }
})

test('바이트 수는 파일당 상한 이내의 양의 정수여야 한다', () => {
  for (const size of [
    0,
    -1,
    1.5,
    NaN,
    Infinity,
    '1',
    null,
    undefined,
    limit + 1,
  ]) {
    assert.equal(accepts([{ ...file, size }]), false, String(size))
  }
})
