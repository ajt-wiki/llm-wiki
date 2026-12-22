import { SCHEDULE_VISIBILITY } from '@/shared/constants/enums'

/**
 * 관리자 일정 화면의 입력을 저장 요청으로 바꾼다.
 * 「대상」은 AI가 문서에서 찾아 넣은 값이고 이 화면에는 고치는 칸이 없다. 비워 보내면 지워지므로 읽어 온 값을 그대로 돌려보낸다.
 */
export function adminSchedulePayload(values, initial) {
  return {
    title: values.title,
    content: values.content || null,
    targetText: initial?.targetText ?? null,
    location: values.location || null,
    visibilityType: values.visibilityType,
    scopeKeys: values.visibilityType === SCHEDULE_VISIBILITY.ALL ? [] : values.scopeKeys,
    startAt: new Date(values.startAt).toISOString(),
    endAt: new Date(values.endAt).toISOString(),
  }
}
