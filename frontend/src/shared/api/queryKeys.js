// react-query queryKey 중앙 관리.
// 규칙: [도메인, 하위리소스, 파라미터] 배열. 목록은 필터 객체를 마지막에 둔다.
// 무효화(invalidate) 시 접두 배열로 범위를 지정한다. 예: queryClient.invalidateQueries({ queryKey: qk.schedules.all })
export const qk = {
  me: ['me'],
  // 메뉴에 띄울 새 답변·새 반려·들어가기 요청 수
  notices: ['me', 'notices'],

  users: {
    all: ['users'],
    list: (filters) => ['users', 'list', filters ?? {}],
    detail: (userId) => ['users', 'detail', String(userId)],
  },

  signupRequests: {
    all: ['signup-requests'],
    list: (filters) => ['signup-requests', 'list', filters ?? {}],
  },

  departments: {
    all: ['departments'],
    list: ['departments', 'list'],
    signupList: ['signup-departments'],
  },

  spaces: {
    all: ['spaces'],
    list: ['spaces', 'list'],
    members: (scopeKey) => ['spaces', 'members', scopeKey],
    // 「공간 찾기」
    directory: ['spaces', 'directory'],
    joinRequests: (scopeKey) => ['spaces', 'join-requests', scopeKey],
  },

  activityLogs: {
    all: ['activity-logs'],
    list: (filters) => ['activity-logs', 'list', filters ?? {}],
  },

  schedules: {
    all: ['schedules'],
    list: (range) => ['schedules', 'list', range ?? {}],
    detail: (scheduleId) => ['schedules', 'detail', String(scheduleId)],
  },

  documents: {
    all: ['documents'],
    list: (filters) => ['documents', 'list', filters ?? {}],
    detail: (documentId) => ['documents', 'detail', String(documentId)],
    // 파일을 바꿔도 문서 ID는 같다. 내용 해시까지 넣어야 바꾸기 전 파일을 다시 보여 주지 않는다.
    file: (documentId, contentHash) => ['documents', 'file', String(documentId), contentHash ?? null],
    versions: (documentId) => ['documents', 'versions', String(documentId)],
    similar: (documentId, scopeKey) => ['documents', 'similar', String(documentId), scopeKey ?? null],
    // 「지운 자료」. 자료를 지우거나 되살리면 documents.all 과 함께 새로 읽힌다.
    deleted: ['documents', 'deleted'],
  },

  versionRetention: {
    all: ['version-retention'],
    current: ['version-retention', 'current'],
    preview: (keepCount) => ['version-retention', 'preview', keepCount ?? null],
  },

  documentCategories: {
    all: ['document-categories'],
    list: (scopeKey) => ['document-categories', 'list', scopeKey ?? null],
  },

  aiJobs: {
    all: ['ai-jobs'],
    list: (filters) => ['ai-jobs', 'list', filters ?? {}],
    detail: (jobId) => ['ai-jobs', 'detail', String(jobId)],
  },

  wikis: {
    all: ['wikis'],
    spaces: ['wiki-spaces'],
    // spaces·categories 는 `wikis` 접두 밖에 있다. AI 작업이 끝난 뒤 트리까지 한 번에
    // 무효화하려면 이 접두 키가 따로 필요하다.
    categoriesAll: ['wiki-categories'],
    categories: (scopeKey) => ['wiki-categories', scopeKey],
    // 필터별로 캐시가 갈리므로, 목록 전체를 무효화할 때는 접두 키(listAll)를 쓴다.
    listAll: ['wikis', 'list'],
    list: (filters) => ['wikis', 'list', filters ?? {}],
    detail: (wikiId) => ['wikis', 'detail', String(wikiId)],
    chat: (wikiId) => ['wikis', 'detail', String(wikiId), 'chat'],
    // 본문 검색. `wikis` 접두 안에 두어 위키가 바뀌면 함께 무효화된다.
    search: (keyword) => ['wikis', 'search', keyword],
  },

  inquiries: {
    all: ['inquiries'],
    list: (filters) => ['inquiries', 'list', filters ?? {}],
    detail: (inquiryId) => ['inquiries', 'detail', String(inquiryId)],
    assignees: ['inquiry-assignees'],
  },

  questions: {
    all: ['questions'],
    history: (filters) => ['questions', 'history', filters ?? {}],
  },

  answers: {
    detail: (question) => ['answers', question],
  },
}
