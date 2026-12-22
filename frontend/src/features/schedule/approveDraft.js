// AI가 찾은 일정을 승인한다. 화면에서 고친 내용이 있으면(changes) 먼저 저장한다.
// 저장과 승인 모두 내가 마지막으로 본 updatedAt을 보내, 그사이 다른 관리자가 고친 내용을 덮거나 못 본 채 공개하지 않게 한다.
// 방금 저장했으면 저장 응답의 updatedAt이 내가 마지막으로 본 값이다.
export async function approveDraft({ draft, changes, update, approve }) {
  let expectedUpdatedAt = draft.updatedAt
  if (changes) {
    const saved = await update({ scheduleId: draft.id, expectedUpdatedAt, ...changes })
    expectedUpdatedAt = saved.updatedAt
  }
  return approve({ scheduleId: draft.id, expectedUpdatedAt })
}
