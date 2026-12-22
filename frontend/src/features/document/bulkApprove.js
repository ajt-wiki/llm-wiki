// 자료 승인 화면에서 고른 여러 자료를 승인한다. 따로 만든 일괄 API 없이 하나씩 승인하는 요청을 그대로 쓴다.
// 승인마다 AI 작업과 활동 기록이 하나씩 생기는 것은 하나씩 누를 때와 같다.
// 이미 있는 자료의 새 버전일 수 있는 자료는 사람이 정해야 해서 승인하지 않고 남긴다(needsOneByOne).
const CONCURRENCY = 3
const FALLBACK_MESSAGE = '승인하지 못했습니다. 다시 시도해주세요.'

/**
 * 목록에서 본 파일 내용 값(contentHash)으로 승인한다. 그사이 파일이 바뀐 자료는 서버가 그 자료만 거절한다.
 * holdBack(document)이 참인 자료는 승인하지 않고 held 로 돌려준다(이미 있는 자료의 새 버전인지 사람이 정해야 할 때).
 * 서버에 한꺼번에 몰리지 않게 동시에 셋까지만 보낸다. 결과는 보낸 순서와 상관없이 받은 목록의 순서다.
 * @returns {Promise<{ approved: object[], responses: object[], held: object[], failed: { document: object, message: string }[] }>}
 */
export async function approveEach(documents, approve, holdBack = async () => false) {
  const outcomes = new Array(documents.length)
  let next = 0
  async function worker() {
    while (next < documents.length) {
      const index = next
      next += 1
      const document = documents[index]
      try {
        outcomes[index] = (await holdBack(document))
          ? { held: true }
          : { response: await approve(document.documentId, document.contentHash) }
      } catch (error) {
        outcomes[index] = { message: error?.message || FALLBACK_MESSAGE }
      }
    }
  }
  await Promise.all(Array.from({ length: Math.min(CONCURRENCY, documents.length) }, worker))

  const result = { approved: [], responses: [], held: [], failed: [] }
  outcomes.forEach((outcome, index) => {
    if ('response' in outcome) {
      result.approved.push(documents[index])
      result.responses.push(outcome.response)
    } else if (outcome.held) {
      result.held.push(documents[index])
    } else {
      result.failed.push({ document: documents[index], message: outcome.message })
    }
  })
  return result
}

/**
 * 비슷한 자료(GET /documents/:id/similar) 가운데 이미 승인된 것이 있으면 하나씩 열어 승인해야 한다.
 * 하나씩 승인할 때 「새 버전으로 올리기」나 「내용이 같은 자료」를 보고 정하는 경우다.
 * 승인 대기 중인 자료끼리 비슷한 것은 고를 것이 없어 함께 승인해도 된다.
 */
export function needsOneByOne(similar) {
  return similar.some((existing) => existing.approvalStatus === 'approved')
}

/** 「모두 선택」. 보이는 자료를 모두 골랐으면 모두 풀고, 아니면 보이는 자료를 모두 고른다. */
export function toggleAll(checkedIds, visibleIds) {
  const allChecked = visibleIds.length > 0 && visibleIds.every((id) => checkedIds.has(id))
  return new Set(allChecked ? [] : visibleIds)
}

/** 고른 자료 가운데 지금 목록에 있는 것. 다른 관리자가 처리해 빠진 자료는 세지 않는다. */
export function checkedOf(documents, checkedIds) {
  return documents.filter((document) => checkedIds.has(document.documentId))
}

/** 한꺼번에 승인한 결과를 한 줄로. */
export function bulkResultText({ approved, held = [], failed }) {
  if (held.length === 0 && failed.length === 0) return `${approved.length}개 자료를 승인했습니다. AI가 위키에 반영합니다.`
  if (approved.length === 0 && held.length === 0) return `${failed.length}개 모두 승인하지 못했습니다`
  const parts = approved.length > 0 ? [`${approved.length}개 승인`] : []
  if (held.length > 0 && failed.length > 0) parts.push(`${held.length}개는 하나씩 승인해야 하고 ${failed.length}개는 실패`)
  else if (held.length > 0) parts.push(`${held.length}개는 하나씩 승인해야 합니다`)
  else parts.push(`${failed.length}개는 실패`)
  return parts.join(', ')
}
