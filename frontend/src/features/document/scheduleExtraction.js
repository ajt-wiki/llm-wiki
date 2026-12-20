/** 일정 파일을 읽는 창에 적을 말. 하나라도 실패하면 다 찾았다고 하지 않는다. */
export function extractionMessage({ running, found, failed }) {
  if (running > 0) {
    return {
      title: '파일에서 일정을 찾고 있습니다',
      description: '몇 분 걸릴 수 있습니다. 다른 화면으로 가도 되지만, 새로고침하거나 탭을 닫으면 멈춥니다.',
    }
  }
  if (failed > 0) {
    return {
      title: found > 0 ? `${failed}개 파일에서 일정을 찾지 못했습니다` : '일정을 찾지 못했습니다',
      description: `파일은 읽을 차례에 그대로 남아 있습니다. 날짜가 적힌 파일인지 확인하고 다시 해 보세요.${
        found > 0 ? ' 찾은 일정은 일정 관리의 승인 대기에 있습니다.' : ''
      }`,
    }
  }
  return {
    title: '일정을 다 찾았습니다',
    description: '찾은 일정은 일정 관리의 승인 대기에 있습니다. 승인하면 달력에 보입니다.',
  }
}

// 백엔드는 파일은 읽었지만 일정이 하나도 없으면 오류가 아니라 200 no_schedule 로 답한다.
const NO_SCHEDULE_REASON = '이 파일에서 날짜가 있는 일정을 찾지 못했습니다.'

function failureReason(error) {
  return error?.fieldErrors?.[0]?.message ?? error?.message ?? '서버에 연결하지 못했습니다.'
}

/**
 * 파일마다 보낸 `POST /schedule-sources` 결과(Promise.allSettled)를 찾은 것과 못 찾은 것으로 나눈다.
 * 일정이 없다는 답도 못 찾은 것이다 — 파일을 읽을 차례에 남겨 다른 파일로 바꾸거나 다시 해 볼 수 있게 한다.
 */
export function sortExtractionResults(documents, settled) {
  const found = []
  const failed = []
  documents.forEach((document, index) => {
    const result = settled[index]
    if (result?.status !== 'fulfilled') {
      failed.push({ document, reason: failureReason(result?.reason) })
    } else if (result.value?.status === 'no_schedule' || (result.value?.draftSchedules ?? []).length === 0) {
      failed.push({ document, reason: NO_SCHEDULE_REASON })
    } else {
      found.push(document)
    }
  })
  return { found, failed }
}
