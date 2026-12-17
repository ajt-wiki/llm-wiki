// 목 모드에서 홈·위키·문서 화면을 채우는 자료. 날짜를 오늘 기준으로 만들어, 언제 켜도
// 「최근에 바뀐 위키」와 「이번 주 일정」이 비지 않는다.
import { ALL_SCOPE_KEY, DOCUMENT_APPROVAL, DOCUMENT_STATUS } from '@/shared/constants/enums'

const DAY = 24 * 60 * 60 * 1000
export const daysFromNow = (days, hour = 14, minute = 0) => {
  const date = new Date(Date.now() + days * DAY)
  date.setHours(hour, minute, 0, 0)
  return date.toISOString()
}

const MIME = {
  pdf: 'application/pdf',
  docx: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
  txt: 'text/plain',
  md: 'text/markdown',
}

const document = (documentId, originalFileName, kilobytes, scopeKey, documentCategoryId, daysAgo, more = {}) => ({
  documentId,
  originalFileName,
  mimeType: MIME[originalFileName.split('.').pop()],
  fileSize: kilobytes * 1024,
  documentCategoryId,
  scopeKey,
  approvalStatus: DOCUMENT_APPROVAL.APPROVED,
  status: DOCUMENT_STATUS.COMPLETED,
  failureReason: null,
  documentWikiRefs: [],
  uploaderId: '2',
  uploadedAt: daysFromNow(-daysAgo),
  ...more,
})

export const libraryCategories = [
  { documentCategoryId: '5', scopeKey: ALL_SCOPE_KEY, name: '온보딩', description: '새로 온 직원이 볼 자료' },
  { documentCategoryId: '6', scopeKey: ALL_SCOPE_KEY, name: '총무', description: '회의실, 비품, 출입' },
  { documentCategoryId: '7', scopeKey: ALL_SCOPE_KEY, name: '회계', description: '출장비, 법인카드' },
]

export const libraryDocuments = [
  document('21', '출장비_정산_기준_최종_진짜최종.pdf', 840, ALL_SCOPE_KEY, '7', 6, { versionNo: 4, documentWikiRefs: ['111'] }),
  document('22', '신규입사자_첫주_안내.docx', 310, ALL_SCOPE_KEY, '5', 9, { documentWikiRefs: ['112'] }),
  document('23', '회의실_예약_규칙.txt', 3, ALL_SCOPE_KEY, '6', 15, { documentWikiRefs: ['113'] }),
  document('24', '건강검진_안내_2026.pdf', 720, 'S-hr', '2', 12, { documentWikiRefs: ['107'] }),
  document('25', '재택근무_운영_지침.docx', 180, 'S-hr', '1', 20, { versionNo: 2, documentWikiRefs: ['105'] }),
  document('26', '경조사_지원_기준.pdf', 260, 'S-hr', '2', 12, { documentWikiRefs: ['106'] }),
]

export const libraryWikiCategories = [
  { wikiCategoryId: '12', scopeKey: 'S-hr', name: '입사와 퇴사', description: 'AI가 분류한 입사·퇴사 절차' },
  { wikiCategoryId: '13', scopeKey: ALL_SCOPE_KEY, name: '돈과 정산', description: 'AI가 분류한 정산 기준' },
  { wikiCategoryId: '14', scopeKey: ALL_SCOPE_KEY, name: '회사 생활', description: 'AI가 분류한 회사 생활 안내' },
]

export const LEAVE_WIKI = `# 휴가 규정

## 연차

1년 동안 80% 넘게 출근하면 연차 15일이 생깁니다.[^1] 입사한 지 1년이 안 됐다면 한 달을 개근할 때마다 하루씩 생깁니다.[^1]

## 신청하는 방법

쉬는 날 3일 전까지 팀장에게 신청합니다.[^2] 급한 일이면 당일 아침에 알리고 출근한 뒤 신청해도 됩니다.[^2]

| 종류 | 쓰는 단위 | 신청 기한 |
| --- | --- | --- |
| 연차 | 하루 | 3일 전 |
| 반차 | 오전 또는 오후 4시간 | 하루 전 |

## 남은 연차

그해에 쓰지 못한 연차는 다음 해로 넘어가지 않습니다.[^1] 회사 사정으로 쓰지 못했다면 수당으로 받습니다.[^1]

남은 날을 쓰고 싶은 곳이 없다면 [복지 포인트 안내](pages/102.md)도 함께 보세요.

[^1]: 취업규칙.pdf, 제32조 — "1년간 80퍼센트 이상 출근한 직원에게 15일의 유급휴가를 준다."
[^2]: 연차_사용_안내.docx, 2쪽 — "휴가 사용일 3일 전까지 소속 팀장에게 신청한다."`

const wiki = (wikiId, title, summary, scopeKey, wikiCategoryId, daysAgo, evidenceDocumentIds, body, relatedWikiIds = []) => ({
  wikiId,
  title,
  summary,
  contentMarkdown: `# ${title}\n\n${body}`,
  wikiCategoryId,
  scopeKey,
  evidenceDocumentIds,
  relatedWikiIds,
  updatedAt: daysFromNow(-daysAgo),
})

export const libraryWikis = [
  wiki('104', '근무 시간과 지각', '출근 시간과 지각·조퇴 처리 기준', 'S-hr', '9', 18, ['1'],
    '근무 시간은 오전 9시부터 오후 6시까지입니다.[^1] 30분 넘게 늦으면 팀장에게 먼저 알립니다.[^1]\n\n[^1]: 취업규칙.pdf, 제21조 — "근무 시간은 09시부터 18시까지로 한다."', ['101']),
  wiki('105', '재택근무', '재택근무를 쓸 수 있는 날과 신청 방법', 'S-hr', '9', 20, ['25'],
    '일주일에 이틀까지 재택근무를 할 수 있습니다.[^1] 전날 오후 5시까지 팀장에게 알립니다.[^1]\n\n[^1]: 재택근무_운영_지침.docx, 1쪽 — "재택근무는 주 2일 이내로 한다."', ['101']),
  wiki('106', '경조사 지원', '결혼·장례 때 받는 휴가와 지원금', 'S-hr', '10', 24, ['26'],
    '본인이 결혼하면 휴가 5일과 축의금 50만 원을 받습니다.[^1]\n\n[^1]: 경조사_지원_기준.pdf, 표 1 — "본인 결혼: 휴가 5일, 500,000원"', ['101']),
  wiki('107', '건강검진', '해마다 받는 건강검진 대상과 기간', 'S-hr', '10', 12, ['24'],
    '모든 직원은 해마다 한 번 건강검진을 받습니다.[^1] 검진받는 날은 반나절 쉽니다.[^1]\n\n[^1]: 건강검진_안내_2026.pdf, 1쪽 — "검진 당일 4시간의 공가를 부여한다."'),
  wiki('108', '퇴사 절차', '퇴사할 때 넘겨야 할 것과 순서', 'S-hr', '12', 30, ['1'],
    '퇴사하기 30일 전까지 팀장에게 알립니다.[^1]\n\n[^1]: 취업규칙.pdf, 제48조 — "퇴직하고자 하는 자는 30일 전에 통보한다."'),
  wiki('111', '출장비 정산', '출장에서 쓴 돈을 돌려받는 기준과 기한', ALL_SCOPE_KEY, '13', 6, ['21'],
    '출장에서 돌아온 뒤 7일 안에 영수증과 함께 정산을 올립니다.[^1] 하루 식비는 3만 원까지입니다.[^1]\n\n[^1]: 출장비_정산_기준_최종_진짜최종.pdf, 2쪽 — "복귀 후 7일 이내에 정산한다."'),
  wiki('112', '입사 첫 주', '계정 만들기부터 첫 회의까지 날짜별 안내', ALL_SCOPE_KEY, '14', 9, ['22'],
    '첫날에는 노트북과 출입증을 받고 회사 계정을 만듭니다.[^1]\n\n[^1]: 신규입사자_첫주_안내.docx, 1쪽 — "입사 1일 차: 장비 수령, 계정 생성"', ['113']),
  wiki('113', '회의실 예약', '회의실을 잡고 취소하는 방법', ALL_SCOPE_KEY, '14', 15, ['23'],
    '회의실은 2주 앞까지 잡을 수 있습니다.[^1] 10분이 지나도 오지 않으면 예약이 풀립니다.[^1]\n\n[^1]: 회의실_예약_규칙.txt — "예약은 14일 전부터 가능"', ['112']),
]

const schedule = (scheduleId, title, start, end, location = null) => ({
  scheduleId,
  title,
  content: null,
  location,
  visibilityType: 'all',
  startAt: start,
  endAt: end,
  status: 'approved',
})

export const librarySchedules = [
  schedule('101', '주간 회의', daysFromNow(0, 16), daysFromNow(0, 17), '3층 회의실'),
  schedule('102', '소방 점검', daysFromNow(1, 10), daysFromNow(1, 12), '건물 전체'),
  schedule('103', '연말 정산 설명회', daysFromNow(3, 14), daysFromNow(3, 15), '대강당'),
  schedule('104', '법인카드 마감', daysFromNow(5, 18), daysFromNow(5, 18, 30)),
]
