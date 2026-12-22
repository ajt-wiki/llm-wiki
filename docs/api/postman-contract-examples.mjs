export const publicContractVersion = "2.2.1";
export const internalContractVersion = "1.15.3";

const timestamp = "2026-07-27T09:00:00Z";
const requestId = "01KABCDEF123456789";

const page = (items) => ({
  items,
  page: 1,
  size: 20,
  totalCount: items.length,
  totalPages: items.length ? 1 : 0,
});

const department = {
  departmentId: "1",
  name: "개발부",
};

const spaceMembership = {
  scopeKey: "S4f1c2a",
  name: "신제품 준비",
  role: "member",
};

const user = {
  userId: "1",
  email: "employee@ajt.com",
  name: "홍길동",
  employeeNo: "AJT-2026-0001",
  role: "member",
  department,
  signupStatus: "approved",
  accountStatus: "active",
  spaces: [spaceMembership],
};

const schedule = {
  scheduleId: "31",
  title: "프로젝트 회의",
  content: "주간 진행 상황 공유",
  targetText: "개발부",
  location: "3층 회의실",
  visibilityType: "space",
  scopeKeys: ["S4f1c2a"],
  startAt: "2026-08-03T01:00:00Z",
  endAt: "2026-08-03T03:00:00Z",
  status: "approved",
};

const inquiryAssignee = {
  assigneeId: "7",
  name: "김관리",
  department: {
    departmentId: "2",
    name: "인사부",
  },
};

const inquiryAssigneeCandidate = {
  ...inquiryAssignee,
  superAdmin: false,
  managedSpaces: [{ scopeKey: "S4f1c2a", name: "신제품 준비" }],
};

const inquiry = {
  inquiryId: "55",
  title: "연차 문의",
  content: "연차 사용 기준이 궁금합니다.",
  priority: "normal",
  status: "pending",
  author: {
    userId: "1",
    name: "홍길동",
    department,
  },
  assignee: inquiryAssignee,
  attachments: [],
  answer: null,
  createdAt: timestamp,
};

const contracts = {
  "POST /api/v1/auth/login": {
    success: {
      httpStatus: 200,
      body: {
        expiresIn: 3600,
        user,
      },
      headers: [
        {
          key: "Set-Cookie",
          value: "AJT_ACCESS_TOKEN=eyJhbGciOiJIUzI1NiJ9.example; Path=/; HttpOnly; Secure; SameSite=Lax",
        },
      ],
    },
    error: {
      httpStatus: 401,
      errorCode: "INVALID_CREDENTIALS",
      message: "이메일 또는 비밀번호가 올바르지 않습니다.",
    },
  },
  "GET /api/v1/auth/csrf": {
    success: {
      httpStatus: 200,
      body: { message: "CSRF 토큰을 발급했습니다." },
      headers: [
        {
          key: "Set-Cookie",
          value: "XSRF-TOKEN=csrf-token-example; Path=/; Secure; SameSite=Lax",
        },
      ],
    },
    error: {
      httpStatus: 500,
      errorCode: "CSRF_TOKEN_ISSUE_FAILED",
      message: "CSRF 토큰을 발급하지 못했습니다.",
    },
  },
  "POST /api/v1/auth/logout": {
    success: {
      httpStatus: 200,
      body: { message: "로그아웃했습니다." },
      headers: [
        {
          key: "Set-Cookie",
          value: "AJT_ACCESS_TOKEN=; Path=/; HttpOnly; Secure; SameSite=Lax; Max-Age=0",
        },
      ],
    },
    error: {
      httpStatus: 401,
      errorCode: "UNAUTHORIZED",
      message: "인증이 필요합니다.",
    },
  },
  "POST /api/v1/auth/signup": {
    success: {
      httpStatus: 202,
      body: {
        userId: "10",
        email: "employee@ajt.com",
        name: "홍길동",
        role: "member",
        departmentId: "1",
        employeeNo: null,
        signupStatus: "pending",
        accountStatus: "inactive",
      },
    },
    error: {
      httpStatus: 409,
      errorCode: "SIGNUP_ALREADY_PENDING",
      message: "이미 가입 승인 대기 중인 이메일입니다.",
    },
  },
  "GET /api/v1/signup-departments": {
    success: {
      httpStatus: 200,
      body: {
        items: [
          department,
          {
            departmentId: "2",
            name: "인사부",
          },
        ],
      },
    },
    error: {
      httpStatus: 500,
      errorCode: "INTERNAL_SERVER_ERROR",
      message: "부서 목록을 불러오지 못했습니다.",
    },
  },
  "GET /api/v1/me": {
    success: {
      httpStatus: 200,
      body: {
        ...user,
        createdAt: "2026-07-01T02:00:00Z",
        updatedAt: "2026-07-27T09:00:00Z",
      },
    },
    error: {
      httpStatus: 401,
      errorCode: "INVALID_ACCESS_TOKEN",
      message: "로그인이 필요합니다.",
    },
  },
  "GET /api/v1/users": {
    success: {
      httpStatus: 200,
      body: page([
        {
          ...user,
          spaces: [],
          createdAt: "2026-07-01T02:00:00Z",
        },
      ]),
    },
    error: {
      httpStatus: 403,
      errorCode: "ADMIN_PERMISSION_REQUIRED",
      message: "관리자 권한이 필요합니다.",
    },
  },
  "POST /api/v1/signup-requests/:userId/approve": {
    success: {
      httpStatus: 200,
      body: {
        userId: "10",
        employeeNo: "AJT-2026-0010",
        signupStatus: "approved",
        accountStatus: "active",
        approvedAt: timestamp,
      },
    },
    error: {
      httpStatus: 409,
      errorCode: "INVALID_SIGNUP_STATUS",
      message: "승인 대기 상태의 신청만 승인할 수 있습니다.",
    },
  },
  "GET /api/v1/departments": {
    success: {
      httpStatus: 200,
      body: {
        items: [
          department,
          {
            departmentId: "2",
            name: "인사부",
          },
        ],
      },
    },
    error: {
      httpStatus: 401,
      errorCode: "INVALID_ACCESS_TOKEN",
      message: "로그인이 필요합니다.",
    },
  },
  "GET /api/v1/spaces": {
    success: {
      httpStatus: 200,
      body: {
        items: [
          {
            scopeKey: "S4f1c2a",
            name: "신제품 준비",
            myRole: "manager",
            canManage: true,
            memberCount: 4,
            managerCount: 1,
            hidden: false,
            joinRequestCount: 1,
          },
        ],
      },
    },
    error: {
      httpStatus: 401,
      errorCode: "INVALID_ACCESS_TOKEN",
      message: "로그인이 필요합니다.",
    },
  },
  "PUT /api/v1/spaces/:scopeKey/members/:userId": {
    success: {
      httpStatus: 200,
      body: {
        userId: "1",
        name: "홍길동",
        email: "employee@ajt.com",
        department,
        role: "member",
        joinedAt: timestamp,
        accountStatus: "active",
      },
    },
    error: {
      httpStatus: 409,
      errorCode: "SPACE_MEMBER_NOT_ELIGIBLE",
      message: "가입이 승인된 활성 사용자만 공간에 넣을 수 있습니다.",
    },
  },
  "GET /api/v1/company-spaces": {
    success: {
      httpStatus: 200,
      body: {
        items: [
          {
            scopeKey: "S4f1c2a",
            name: "신제품 준비",
            managers: [{ userId: "8", name: "이관리" }],
            memberCount: 4,
            myStatus: "pending",
            myRequest: {
              requestId: "12",
              scopeKey: "S4f1c2a",
              status: "pending",
              reason: "견적서를 같이 봐야 합니다.",
              requestedAt: timestamp,
              decidedAt: null,
              decidedByName: null,
            },
            canRequest: false,
          },
        ],
      },
    },
    error: {
      httpStatus: 401,
      errorCode: "INVALID_ACCESS_TOKEN",
      message: "로그인이 필요합니다.",
    },
  },
  "POST /api/v1/spaces/:scopeKey/join-requests": {
    success: {
      httpStatus: 201,
      body: {
        requestId: "12",
        scopeKey: "S4f1c2a",
        status: "pending",
        reason: "견적서를 같이 봐야 합니다.",
        requestedAt: timestamp,
        decidedAt: null,
        decidedByName: null,
      },
    },
    error: {
      httpStatus: 409,
      errorCode: "SPACE_JOIN_ALREADY_REQUESTED",
      message: "이미 들어가기를 요청한 공간입니다. 관리자가 답할 때까지 기다려 주세요.",
    },
  },
  "POST /api/v1/space-join-requests/:requestId/approve": {
    success: {
      httpStatus: 200,
      body: {
        requestId: "12",
        scopeKey: "S4f1c2a",
        status: "approved",
        reason: "견적서를 같이 봐야 합니다.",
        requestedAt: timestamp,
        decidedAt: timestamp,
        decidedByName: "이관리",
      },
    },
    error: {
      httpStatus: 404,
      errorCode: "SPACE_JOIN_REQUEST_NOT_FOUND",
      message: "들어가기 요청을 찾을 수 없습니다. 요청한 사람이 취소했을 수 있습니다.",
    },
  },
  "GET /api/v1/version-retention": {
    success: {
      httpStatus: 200,
      body: {
        keepCount: 10,
        minimumAgeDays: 30,
        stored: { count: 214, bytes: 1288490188 },
        updatedByName: "김관리",
        updatedAt: timestamp,
      },
    },
    error: {
      httpStatus: 403,
      errorCode: "ADMIN_PERMISSION_REQUIRED",
      message: "옛 버전 보관은 최고관리자만 정할 수 있습니다.",
    },
  },
  "GET /api/v1/version-retention/preview": {
    success: { httpStatus: 200, body: { count: 37, bytes: 440401920 } },
    error: {
      httpStatus: 400,
      errorCode: "INVALID_REQUEST",
      message: "남길 개수는 1개에서 100개까지 정할 수 있습니다.",
    },
  },
  "PUT /api/v1/version-retention": {
    success: {
      httpStatus: 200,
      body: {
        keepCount: 10,
        minimumAgeDays: 30,
        stored: { count: 214, bytes: 1288490188 },
        updatedByName: "김관리",
        updatedAt: timestamp,
      },
    },
    error: {
      httpStatus: 400,
      errorCode: "INVALID_REQUEST",
      message: "남길 개수는 1개에서 100개까지 정할 수 있습니다.",
    },
  },
  "PUT /api/v1/documents/:documentId/version-retention": {
    success: { httpStatus: 204 },
    error: {
      httpStatus: 403,
      errorCode: "FORBIDDEN",
      message: "접근 권한이 없습니다.",
    },
  },
  "GET /api/v1/activity-logs": {
    success: {
      httpStatus: 200,
      body: {
        items: [
          {
            activityId: "120",
            action: "document_approved",
            actorName: "김관리",
            scopeKey: "S4f1c2a",
            spaceName: "신제품 준비",
            target: "견적 규정.pdf",
            detail: null,
            createdAt: timestamp,
          },
        ],
        page: 1,
        size: 20,
        totalCount: 1,
      },
    },
    error: {
      httpStatus: 403,
      errorCode: "FORBIDDEN",
      message: "접근 권한이 없습니다.",
    },
  },
  "GET /api/v1/deleted-documents": {
    success: {
      httpStatus: 200,
      body: {
        items: [
          {
            documentId: "15",
            originalFileName: "취업규칙.pdf",
            mimeType: "application/pdf",
            fileSize: 204800,
            versionNo: 2,
            documentCategoryName: "사내 규정",
            scopeKey: "S4f1c2a",
            spaceName: "신제품 준비",
            deletedBy: { userId: "1", name: "김관리" },
            deletedAt: timestamp,
            purgeAt: "2026-08-26T09:00:00Z",
          },
        ],
      },
    },
    error: {
      httpStatus: 403,
      errorCode: "FORBIDDEN",
      message: "접근 권한이 없습니다.",
    },
  },
  "POST /api/v1/deleted-documents/:documentId/restore": {
    success: {
      httpStatus: 202,
      body: {
        documentId: "15",
        jobId: "42",
        status: "waiting",
      },
    },
    error: {
      httpStatus: 409,
      errorCode: "DUPLICATE_DOCUMENT",
      message: "'취업규칙.pdf' 은(는) 이 공간에 이미 있는 '취업규칙_최종.pdf' 와(과) 내용이 같습니다.",
    },
  },
  "DELETE /api/v1/deleted-documents/:documentId": {
    success: { httpStatus: 204 },
    error: {
      httpStatus: 404,
      errorCode: "NOT_FOUND",
      message: "요청한 리소스를 찾을 수 없습니다.",
    },
  },
  "POST /api/v1/documents/:documentId/approve": {
    success: {
      httpStatus: 202,
      body: {
        documentId: "15",
        approvalStatus: "approved",
        rejectionReason: null,
        jobId: "42",
      },
    },
    error: {
      httpStatus: 409,
      errorCode: "DOCUMENT_CHANGED",
      message: "확인하는 동안 파일이 바뀌었습니다. 자료를 다시 열어 확인해주세요.",
    },
  },
  "POST /api/v1/documents/:documentId/reject": {
    success: {
      httpStatus: 200,
      body: {
        documentId: "15",
        approvalStatus: "rejected",
        rejectionReason: "올해 개정된 파일로 바꿔 주세요.",
        jobId: null,
      },
    },
    error: {
      httpStatus: 409,
      errorCode: "INVALID_DOCUMENT_STATUS",
      message: "승인을 기다리는 자료가 아닙니다.",
    },
  },
  "POST /api/v1/documents": {
    success: {
      httpStatus: 202,
      body: {
        documentIds: ["15", "16"],
        scopeKey: "S4f1c2a",
        status: "uploaded",
        approvalStatus: "pending",
        createdAt: timestamp,
        jobId: null,
      },
    },
    error: {
      httpStatus: 400,
      errorCode: "INVALID_DOCUMENT_UPLOAD",
      message: "파일 형식, 개수 또는 용량 제한을 확인해주세요.",
      fieldErrors: [
        {
          field: "files",
          reason: "파일당 최대 크기는 20MB입니다.",
        },
      ],
    },
  },
  "POST /api/v1/ai-jobs": {
    success: {
      httpStatus: 202,
      body: {
        jobs: [
          {
            jobId: "42",
            scopeKey: "S4f1c2a",
            status: "waiting",
            documentIds: ["15", "16"],
          },
        ],
      },
    },
    error: {
      httpStatus: 400,
      errorCode: "INVALID_REQUEST",
      message: "카테고리가 지정되지 않은 문서는 AI 작업을 시작할 수 없습니다.",
    },
  },
  "POST /api/v1/ai-jobs/:jobId/start": {
    success: {
      httpStatus: 202,
      body: {
        jobId: "42",
        status: "waiting",
      },
    },
    error: {
      httpStatus: 409,
      errorCode: "RESOURCE_CONFLICT",
      message: "이미 종료된 작업입니다.",
    },
  },
  "GET /api/v1/ai-jobs": {
    success: {
      httpStatus: 200,
      body: page([
        {
          jobId: "42",
          status: "completed",
          documentResults: [
            {
              documentId: "15",
              originalFileName: "문서-15.pdf",
              changeType: "document_added",
              order: 1,
              status: "completed",
              currentStage: "wiki_applied",
              summary: "2024 인사규정 문서에서 연차 산정 기준과 경조사 휴가 항목을 추출해 「2024 인사규정 안내」 Wiki를 새로 만들었습니다.",
              failureReason: null,
              failureStage: null,
              affectedWikis: [
                {
                  wikiId: "101",
                  title: "2024 인사규정 안내",
                  deleted: false,
                },
              ],
            },
          ],
          createdAt: timestamp,
          startedAt: "2026-07-27T09:00:02Z",
          finishedAt: "2026-07-27T09:02:16Z",
          failureReason: null,
        },
        {
          jobId: "41",
          status: "completed",
          documentResults: [
            {
              documentId: "16",
              originalFileName: "문서-16.pdf",
              changeType: "document_removed",
              order: 1,
              status: "failed",
              currentStage: "parsing",
              summary: null,
              failureReason: "스캔된 PDF에서 텍스트를 읽지 못했습니다.",
              failureStage: "context_load",
              affectedWikis: [],
            },
          ],
          createdAt: "2026-07-25T09:00:00Z",
          startedAt: "2026-07-25T09:00:03Z",
          finishedAt: "2026-07-25T09:00:44Z",
          failureReason: null,
        },
      ]),
    },
    error: {
      httpStatus: 400,
      errorCode: "INVALID_REQUEST",
      message: "size는 1 이상 100 이하여야 합니다.",
    },
  },
  "GET /api/v1/ai-jobs/:jobId": {
    success: {
      httpStatus: 200,
      body: {
        jobId: "42",
        status: "processing",
        documentResults: [
          {
            documentId: "15",
            originalFileName: "문서-15.pdf",
            changeType: "document_removed",
            order: 1,
            status: "completed",
            currentStage: "wiki_applied",
            summary: "휴가 규정을 Wiki에 반영했습니다.",
            failureReason: null,
            failureStage: null,
            affectedWikis: [
              {
                wikiId: "101",
                title: "폐지된 연차 규정",
                deleted: true,
              },
              {
                wikiId: "102",
                title: "휴가 규정",
                deleted: false,
              },
            ],
          },
          {
            documentId: "16",
            originalFileName: "문서-16.pdf",
            changeType: "document_added",
            order: 2,
            status: "processing",
            currentStage: "parsing",
            summary: null,
            failureReason: null,
            failureStage: null,
            affectedWikis: [],
          },
        ],
        createdAt: timestamp,
        startedAt: "2026-07-27T09:00:02Z",
        finishedAt: null,
        failureReason: null,
      },
    },
    error: {
      httpStatus: 404,
      errorCode: "AI_JOB_NOT_FOUND",
      message: "AI 작업을 찾을 수 없습니다.",
    },
  },
  "GET /api/v1/wiki-spaces": {
    success: {
      httpStatus: 200,
      body: {
        items: [
          {
            scopeKey: "S4f1c2a",
            name: "신제품 준비",
            canManage: false,
            wikiCount: 5,
          },
        ],
      },
    },
    error: {
      httpStatus: 401,
      errorCode: "INVALID_ACCESS_TOKEN",
      message: "로그인이 필요합니다.",
    },
  },
  "GET /api/v1/wiki-categories": {
    success: {
      httpStatus: 200,
      body: {
        items: [
          {
            wikiCategoryId: "9",
            scopeKey: "S4f1c2a",
            name: "휴가 및 근태",
            description: "AI가 분류한 휴가·근태 규정",
          },
        ],
      },
    },
    error: {
      httpStatus: 400,
      errorCode: "INVALID_SCOPE_KEY",
      message: "scopeKey 형식이 올바르지 않습니다.",
    },
  },
  "GET /api/v1/wikis": {
    success: {
      httpStatus: 200,
      body: page([
        {
          wikiId: "101",
          // 본문 파일명(wiki_path 마지막 세그먼트, 확장자 제외). 본문 내부 링크
          // `pages/{pageKey}.md` 를 wikiId 로 되돌리는 열쇠다. 구형 Wiki 는 wikiId 와 같다.
          pageKey: "a3f2c1d4",
          title: "휴가 규정",
          summary: "연차와 반차 사용 기준",
          wikiCategoryId: "9",
          wikiCategoryName: "휴가 및 근태",
          scopeKey: "S4f1c2a",
          updatedAt: timestamp,
        },
      ]),
    },
    error: {
      httpStatus: 400,
      errorCode: "INVALID_WIKI_FILTER",
      message: "Wiki 조회 조건이 올바르지 않습니다.",
    },
  },
  "GET /api/v1/wikis/:wikiId": {
    success: {
      httpStatus: 200,
      body: {
        wikiId: "101",
        title: "휴가 규정",
        contentMarkdown: "# 휴가 규정\n연차와 반차를 사용할 수 있습니다.",
        category: {
          wikiCategoryId: "9",
          name: "휴가 및 근태",
        },
        scopeKey: "S4f1c2a",
        evidenceDocuments: [
          {
            documentId: "15",
            originalFileName: "취업규칙.pdf",
            downloadUrl: "/api/v1/documents/15/file",
          },
        ],
        relatedWikis: [
          {
            wikiId: "108",
            // 목록의 pageKey 와 같은 의미 — 본문 내부 링크를 wikiId 로 되돌린다.
            pageKey: "b6d1e8f3",
            title: "근태 관리",
          },
        ],
        updatedAt: timestamp,
      },
    },
    error: {
      httpStatus: 404,
      errorCode: "WIKI_NOT_FOUND",
      message: "Wiki가 없거나 접근할 수 없습니다.",
    },
  },
  "POST /api/v1/questions": {
    success: {
      httpStatus: 200,
      body: {
        conversationId: "chat-123",
        questionId: "500",
        questionType: "mixed",
        answer: "연차 규정과 다음 휴가 일정은 다음과 같습니다.",
        sources: [
          {
            type: "wiki",
            wikiId: "101",
            title: "휴가 규정",
            evidenceDocuments: [
              {
                documentId: "15",
                originalFileName: "취업규칙.pdf",
                downloadUrl: "/api/v1/documents/15/file",
              },
            ],
          },
          {
            type: "schedule",
            scheduleId: "31",
            title: "8월 휴가 일정",
          },
        ],
        createdAt: timestamp,
      },
    },
    error: {
      httpStatus: 400,
      errorCode: "INVALID_QUESTION",
      message: "질문 내용을 입력해주세요.",
      fieldErrors: [
        {
          field: "question",
          reason: "질문은 비어 있을 수 없습니다.",
        },
      ],
    },
  },
  "GET /api/v1/questions": {
    success: {
      httpStatus: 200,
      body: page([
        {
          conversationId: "chat-123",
          questionId: "500",
          questionType: "mixed",
          question: "연차 규정과 다음 휴가 일정을 알려줘.",
          answer: "연차 규정과 다음 휴가 일정은 다음과 같습니다.",
          sources: [],
          createdAt: timestamp,
        },
      ]),
    },
    error: {
      httpStatus: 401,
      errorCode: "INVALID_ACCESS_TOKEN",
      message: "로그인이 필요합니다.",
    },
  },
  "POST /api/v1/schedule-sources": {
    success: {
      httpStatus: 201,
      body: {
        sourceGroupKey: "schedule-source-20260727-01",
        status: "extracted",
        draftSchedules: [
          {
            ...schedule,
            status: "draft",
          },
        ],
      },
    },
    error: {
      httpStatus: 400,
      errorCode: "INVALID_SCHEDULE_SOURCE",
      message: "일정 원본문서 형식 또는 공개 범위가 올바르지 않습니다.",
    },
  },
  "GET /api/v1/schedules": {
    success: {
      httpStatus: 200,
      body: {
        items: [{ ...schedule, updatedAt: timestamp }],
      },
    },
    error: {
      httpStatus: 400,
      errorCode: "INVALID_SCHEDULE_RANGE",
      message: "일정 조회 기간이 올바르지 않습니다.",
    },
  },
  "POST /api/v1/schedules": {
    success: {
      httpStatus: 201,
      body: {
        ...schedule,
        visibilityType: "personal",
        scopeKeys: [],
        ownerId: "1",
      },
    },
    error: {
      httpStatus: 400,
      errorCode: "INVALID_SCHEDULE",
      message: "일정 입력값을 확인해주세요.",
    },
  },
  "GET /api/v1/schedules/:scheduleId": {
    success: [
      {
        name: "200 OK - 사원 응답",
        httpStatus: 200,
        body: { ...schedule, updatedAt: timestamp },
      },
      {
        name: "200 OK - 관리자 응답",
        httpStatus: 200,
        body: {
          ...schedule,
          updatedAt: timestamp,
          sourceDocument: {
            originalFileName: "8월일정.xlsx",
            sourceFileUrl: "/api/v1/schedules/31/source-file",
          },
        },
      },
    ],
    error: {
      httpStatus: 404,
      errorCode: "SCHEDULE_NOT_FOUND",
      message: "일정이 없거나 접근할 수 없습니다.",
    },
  },
  "GET /api/v1/inquiry-assignees": {
    success: {
      httpStatus: 200,
      body: {
        items: [inquiryAssigneeCandidate],
      },
    },
    error: {
      httpStatus: 401,
      errorCode: "INVALID_ACCESS_TOKEN",
      message: "로그인이 필요합니다.",
    },
  },
  "POST /api/v1/inquiries": {
    success: {
      httpStatus: 201,
      body: inquiry,
    },
    error: {
      httpStatus: 400,
      errorCode: "INVALID_INQUIRY",
      message: "문의 입력값 또는 이미지 파일을 확인해주세요.",
    },
  },
  "GET /api/v1/inquiries": {
    success: {
      httpStatus: 200,
      body: page([
        {
          inquiryId: inquiry.inquiryId,
          title: inquiry.title,
          author: inquiry.author,
          assignee: inquiry.assignee,
          priority: inquiry.priority,
          status: inquiry.status,
          createdAt: inquiry.createdAt,
          unreadAnswer: false,
        },
      ]),
    },
    error: {
      httpStatus: 400,
      errorCode: "INVALID_INQUIRY_FILTER",
      message: "문의 조회 조건이 올바르지 않습니다.",
    },
  },
  "GET /api/v1/inquiries/:inquiryId": {
    success: {
      httpStatus: 200,
      body: inquiry,
    },
    error: {
      httpStatus: 404,
      errorCode: "INQUIRY_NOT_FOUND",
      message: "문의가 없거나 조회할 수 없습니다.",
    },
  },
  "PATCH /api/v1/inquiries/:inquiryId/assignee": {
    success: {
      httpStatus: 200,
      body: {
        ...inquiry,
        assignee: { assigneeId: "8", name: "이관리", department },
      },
    },
    error: {
      httpStatus: 409,
      errorCode: "INQUIRY_ALREADY_ANSWERED",
      message: "답변을 받은 문의는 담당자를 바꿀 수 없습니다. 더 물을 것은 새 문의로 보내 주세요.",
    },
  },
  "GET /api/v1/me/notices": {
    success: {
      httpStatus: 200,
      body: { unreadAnswerCount: 1, newRejectionCount: 0, pendingJoinRequestCount: 1, joinRequestResultCount: 0 },
    },
    error: {
      httpStatus: 401,
      errorCode: "INVALID_ACCESS_TOKEN",
      message: "로그인이 필요합니다.",
    },
  },
  "POST /internal/v1/source-parses": {
    success: {
      httpStatus: 200,
      body: {
        requestId: "parse-request-1",
        sourceType: "wiki",
        sourceId: "15",
        parsedMarkdown: "# 취업 규칙\n본문...",
        warnings: [],
      },
    },
    error: {
      httpStatus: 400,
      errorCode: "INVALID_SOURCE_PARSE_REQUEST",
      message: "파싱 요청 파일 또는 메타데이터가 올바르지 않습니다.",
    },
  },
  "POST /internal/v1/wiki-transformations": {
    success: {
      httpStatus: 200,
      body: {
        summary: "휴가 규정 Wiki를 생성했습니다.",
        categoryChanges: [
          {
            action: "create",
            tempCategoryId: "category-temp-1",
            name: "휴가 및 근태",
          },
        ],
        wikiChanges: [
          {
            action: "create",
            tempWikiId: "wiki-temp-1",
            // 이 Wiki가 속할 카테고리. 같은 응답의 `categoryChanges[].tempCategoryId`
            // 또는 이미 존재하는 `wikiCategoryId`를 담는다. 이 필드가 없으면 백엔드는
            // 카테고리를 추정해야 하고, 한 응답이 카테고리를 둘 이상 만들면 실패한다.
            wikiCategoryRef: "category-temp-1",
            // `action`이 `create`일 때만 실린다. 신규 페이지의 파일명은 에이전트가 발급한
            // 값이라 `wikiId`에서 유도할 수 없다. 백엔드가 `wiki.wiki_path`(DR-016)를 채우고
            // 본문에 남은 신규 페이지 링크를 실제 ID로 치환하는 데 필요하다.
            wikiPath: "wiki/D1-D2/pages/a3f2c1d4.md",
            title: "휴가 규정",
            contentMarkdown: "# 휴가 규정\n...",
            evidence: [
              {
                documentId: "15",
                footnote: "1",
                location: "3장 휴가",
                quote: "연차는 15일을 부여한다",
              },
            ],
          },
        ],
        relationChanges: [
          {
            action: "add",
            type: "wiki_wiki",
            // 관계의 출발 Wiki. 같은 응답의 `wikiChanges[].tempWikiId` 또는 기존 `wikiId`를 담는다.
            sourceWikiRef: "wiki-temp-1",
            targetWikiRef: "101",
          },
        ],
        indexEntries: [
          {
            wikiRef: "wiki-temp-1",
            order: 1,
            title: "휴가 규정",
            summary: "연차와 반차 사용 기준",
          },
        ],
      },
    },
    error: {
      httpStatus: 400,
      errorCode: "INVALID_WIKI_TRANSFORMATION_REQUEST",
      message: "Wiki 변환 요청 구조가 올바르지 않습니다.",
      failureStage: "context_load",
    },
  },
  "POST /internal/v1/wiki-edits": {
    success: {
      httpStatus: 200,
      body: {
        agentMessage: "중복된 휴가 규정을 하나로 정리했습니다.",
        // 응답 구조는 Wiki 변환과 같다. `action`이 `create`인 항목에는 Wiki 변환과 동일하게
        // `wikiCategoryRef`와 `wikiPath`가 실린다.
        wikiChanges: [
          {
            action: "update",
            wikiId: "100",
            wikiCategoryRef: "9",
            title: "휴가 규정",
            contentMarkdown: "# 휴가 규정\n정리된 본문...",
          },
        ],
        categoryChanges: [],
        relationChanges: [
          {
            action: "add",
            type: "wiki_wiki",
            sourceWikiRef: "100",
            targetWikiRef: "101",
          },
        ],
        indexEntries: [
          {
            wikiRef: "100",
            order: 1,
            title: "휴가 규정",
            summary: "정리된 휴가 규정",
          },
        ],
      },
    },
    error: {
      httpStatus: 400,
      errorCode: "INVALID_WIKI_EDIT_REQUEST",
      message: "Wiki 수정 지시 또는 문맥이 올바르지 않습니다.",
    },
  },
  "POST /internal/v1/schedule-extractions": {
    success: {
      httpStatus: 200,
      body: {
        status: "extracted",
        schedules: [
          {
            order: 1,
            title: "8월 휴가 일정",
            content: "개발부 휴가 일정",
            targetText: "개발부",
            location: "본사",
            visibilityType: "department",
            departmentIds: ["1", "2"],
            startAt: "2026-08-03T01:00:00Z",
            endAt: "2026-08-03T03:00:00Z",
          },
        ],
        warnings: [],
      },
    },
    error: {
      httpStatus: 400,
      errorCode: "INVALID_SCHEDULE_EXTRACTION_REQUEST",
      message: "일정 추출 요청 구조가 올바르지 않습니다.",
    },
  },
  "POST /internal/v1/answers": {
    success: {
      httpStatus: 200,
      body: {
        answer: "연차 규정과 다음 휴가 일정은 다음과 같습니다.",
        // 에이전트가 읽은 자료 중 답변에 사용했다고 신고한 것이다. 읽은 기록과 대조해
        // 걸러지므로, 사용했다고 적어도 실제로 읽지 않은 자료는 여기에 들어올 수 없다.
        // `title` 은 백엔드가 `answer_source.source_title` 에 저장하므로 필수다.
        sources: [
          {
            type: "wiki",
            wikiId: "101",
            title: "휴가 규정",
          },
          {
            type: "schedule",
            scheduleId: "31",
            title: "8월 휴가 일정",
          },
        ],
        // 에이전트가 질문 맥락을 보고 판단한다 (FR-QNA-002). 읽은 자료의 종류가 아니다 —
        // 일정 질문을 Wiki 로 답하는 경우가 있어 결과로 정하면 유형이 뒤집힌다.
        questionType: "mixed",
      },
    },
    error: {
      httpStatus: 500,
      errorCode: "NO_WIKI_OR_SCHEDULE_WAS_READ",
      message: "위키도 일정도 읽지 않아 근거가 없습니다.",
    },
  },

  // ---- Wiki 조회 창구 (FastAPI → Spring Boot) --------------------------------
  // FR-WIKI-002 가 요구하는 "백엔드가 검색·본문·관계 조회 수단을 제공하고 에이전트가
  // 필요한 Wiki 를 선택해 조회한다"의 창구다. 방향이 나머지와 반대다 — FastAPI 가
  // 호출자이고 Spring Boot 가 응답한다.
  //
  // 대표 오류를 404 로 둔 이유: 허가 범위 밖 조회를 403 이 아니라 404 로 돌려주는 것이
  // 이 창구의 핵심 규약이다 (NFR-SEC-003 · FR-ACL-006 존재 여부 비노출).
  "GET /internal/v1/wiki-search": {
    success: {
      httpStatus: 200,
      body: {
        scopeVersion: 47,
        items: [
          {
            wikiId: "101",
            title: "휴가 규정",
            breadcrumb: "휴가 규정 > 연차 > 이월",
            snippet: "연차는 다음 해 3월까지 이월할 수 있다...",
            chunkIndex: 3,
            contentHash:
              "9f2a1c8e4b7d0a35f6c9e2b8d1a4f7c0e3b6d9a2c5f8e1b4d7a0c3f6e9b2d5a8",
          },
        ],
      },
    },
    error: {
      httpStatus: 404,
      errorCode: "WIKI_SCOPE_NOT_FOUND",
      message: "요청한 자료를 찾을 수 없습니다.",
    },
  },
  "GET /internal/v1/wiki-pages": {
    success: {
      httpStatus: 200,
      body: {
        scopeVersion: 47,
        // 다음 페이지가 없으면 null. 정렬이 wikiId 오름차순이라 커서가 항목을
        // 건너뛰거나 겹치지 않는다.
        nextCursor: null,
        items: [
          {
            wikiId: "101",
            title: "휴가 규정",
            summary: "연차와 반차 사용 기준",
            wikiCategoryId: "9",
            categoryName: "휴가 및 근태",
            wikiPath: "wiki/D1-D2/pages/a3f2c1d4.md",
            contentHash:
              "9f2a1c8e4b7d0a35f6c9e2b8d1a4f7c0e3b6d9a2c5f8e1b4d7a0c3f6e9b2d5a8",
            updatedAt: timestamp,
          },
        ],
      },
    },
    error: {
      httpStatus: 404,
      errorCode: "WIKI_SCOPE_NOT_FOUND",
      message: "요청한 자료를 찾을 수 없습니다.",
    },
  },
  "GET /internal/v1/wikis/:wikiId/content": {
    success: {
      httpStatus: 200,
      body: {
        scopeVersion: 47,
        wikiId: "101",
        title: "휴가 규정",
        wikiPath: "wiki/D1-D2/pages/a3f2c1d4.md",
        contentMarkdown:
          "---\ntitle: 휴가 규정\ndescription: 연차와 반차 사용 기준\n---\n\n## 연차\n본문...",
        contentHash:
          "9f2a1c8e4b7d0a35f6c9e2b8d1a4f7c0e3b6d9a2c5f8e1b4d7a0c3f6e9b2d5a8",
      },
    },
    error: {
      httpStatus: 404,
      errorCode: "WIKI_NOT_FOUND",
      message: "요청한 자료를 찾을 수 없습니다.",
    },
  },
  "GET /internal/v1/wikis/:wikiId/relations": {
    success: {
      httpStatus: 200,
      body: {
        scopeVersion: 47,
        wikiId: "101",
        wikiRefs: ["102", "115"],
        documentRefs: ["15"],
        backlinks: ["108"],
      },
    },
    error: {
      httpStatus: 404,
      errorCode: "WIKI_NOT_FOUND",
      message: "요청한 자료를 찾을 수 없습니다.",
    },
  },
  "GET /internal/v1/wiki-spaces/:scopeKey/relations": {
    success: {
      httpStatus: 200,
      body: {
        scopeVersion: 47,
        items: [
          { wikiId: "101", wikiRefs: ["102", "115"], documentRefs: ["15"] },
          { wikiId: "102", wikiRefs: [], documentRefs: ["15", "16"] },
          { wikiId: "115", wikiRefs: ["101"], documentRefs: [] },
        ],
      },
    },
    error: {
      httpStatus: 404,
      errorCode: "WIKI_SCOPE_NOT_FOUND",
      message: "요청한 자료를 찾을 수 없습니다.",
    },
  },
  "GET /internal/v1/wiki-spaces/:scopeKey/index": {
    success: {
      httpStatus: 200,
      body: {
        scopeVersion: 47,
        scopeKey: "S4f1c2a",
        indexMarkdown:
          "# 목차\n\n## 휴가 및 근태\n- [휴가 규정](pages/a3f2c1d4.md) — 연차와 반차 사용 기준\n",
      },
    },
    error: {
      httpStatus: 404,
      errorCode: "WIKI_SCOPE_NOT_FOUND",
      message: "요청한 자료를 찾을 수 없습니다.",
    },
  },
  "GET /internal/v1/wiki-spaces/:scopeKey/categories": {
    success: {
      httpStatus: 200,
      body: {
        scopeVersion: 47,
        items: [
          { wikiCategoryId: "9", name: "휴가 및 근태", wikiCount: 12 },
          { wikiCategoryId: "10", name: "보안", wikiCount: 4 },
        ],
      },
    },
    error: {
      httpStatus: 404,
      errorCode: "WIKI_SCOPE_NOT_FOUND",
      message: "요청한 자료를 찾을 수 없습니다.",
    },
  },
  "GET /internal/v1/documents/:documentId/parsed": {
    success: {
      httpStatus: 200,
      body: {
        documentId: "15",
        originalFileName: "취업규칙.pdf",
        parsedMarkdown: "# 취업 규칙\n본문...",
      },
    },
    error: {
      httpStatus: 404,
      errorCode: "DOCUMENT_NOT_FOUND",
      message: "요청한 자료를 찾을 수 없습니다.",
    },
  },

  // ---- 일정 조회 API (FastAPI → Spring Boot) ----------------------------------
  // 챗봇 에이전트가 질문에 맞는 기간을 정해 직접 조회한다. 권한은 `questionId` 로
  // 판정한다 — 내부 API 키는 호출자가 AI 서버임만 증명하고 "누구 대신 묻는지"는
  // 증명하지 않는다.
  //
  "GET /internal/v1/schedules": {
    success: {
      httpStatus: 200,
      body: {
        items: [
          {
            scheduleId: "31",
            title: "8월 휴가 일정",
            startAt: "2026-08-03T01:00:00Z",
            endAt: "2026-08-03T03:00:00Z",
            targetText: "개발부",
            location: "본사",
          },
        ],
        // 잘린 사실을 모르면 에이전트가 전부 본 것으로 단정한다.
        truncated: false,
      },
    },
    error: {
      httpStatus: 404,
      errorCode: "QUESTION_NOT_FOUND",
      message: "요청한 질문을 찾을 수 없습니다.",
    },
  },
  "GET /internal/v1/schedules/:scheduleId": {
    success: {
      httpStatus: 200,
      body: {
        scheduleId: "31",
        title: "8월 휴가 일정",
        content: "개발부 휴가 일정 안내",
        startAt: "2026-08-03T01:00:00Z",
        endAt: "2026-08-03T03:00:00Z",
        targetText: "개발부",
        location: "본사",
      },
    },
    error: {
      httpStatus: 404,
      errorCode: "SCHEDULE_NOT_FOUND",
      message: "요청한 일정을 찾을 수 없습니다.",
    },
  },
};

const statusText = {
  200: "OK",
  201: "Created",
  202: "Accepted",
  400: "Bad Request",
  401: "Unauthorized",
  403: "Forbidden",
  404: "Not Found",
  409: "Conflict",
  500: "Internal Server Error",
};

const cloneRequest = (requestValue) =>
  JSON.parse(JSON.stringify(requestValue));

const savedExample = (definition, requestValue, defaultName) => ({
  name: definition.name ?? defaultName,
  originalRequest: cloneRequest(requestValue),
  status: statusText[definition.httpStatus],
  code: definition.httpStatus,
  _postman_previewlanguage: "json",
  header: [
    {
      key: "Content-Type",
      value: "application/json",
    },
    {
      key: "X-Request-Id",
      value: requestId,
    },
    ...(definition.headers ?? []),
  ],
  cookie: [],
  body: JSON.stringify(definition.body, null, 2),
});

export function buildSavedExamples(method, path, requestValue) {
  const contract = contracts[`${method} ${path}`];
  if (!contract) return [];

  const successDefinitions = Array.isArray(contract.success)
    ? contract.success
    : [contract.success];
  const successExamples = successDefinitions.map((definition) =>
    savedExample(
      definition,
      requestValue,
      `${definition.httpStatus} ${statusText[definition.httpStatus]} - 성공`,
    ),
  );

  const errorDefinition = {
    ...contract.error,
    body: {
      timestamp,
      status: contract.error.httpStatus,
      error: statusText[contract.error.httpStatus],
      code: contract.error.errorCode,
      message: contract.error.message,
      path,
      fieldErrors: contract.error.fieldErrors ?? [],
    },
  };

  return [
    ...successExamples,
    savedExample(
      errorDefinition,
      requestValue,
      `${errorDefinition.httpStatus} ${statusText[errorDefinition.httpStatus]} - 대표 오류`,
    ),
  ];
}
