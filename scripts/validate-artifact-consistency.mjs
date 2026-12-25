import { existsSync, readdirSync, readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { checkInquiryAttachments, checkRequirementReferences } from "./requirement-checks.mjs";

// 저장소 루트에서 실행한다. 경로는 모두 루트 기준이다.
const read = (path) => readFileSync(path, "utf8");

const failures = [];
const expect = (condition, message) => {
  if (!condition) failures.push(message);
};

// 따옴표 안을 건너뛴다. 문자열 속 `--`·`//`·괄호·쉼표를 구문으로 읽지 않기 위해서다.
const skipQuoted = (text, start, escapes) => {
  const fence = text.startsWith('"""', start) ? '"""' : text[start];
  let index = start + fence.length;
  while (index < text.length && !text.startsWith(fence, index)) {
    index += escapes && text[index] === "\\" ? 2 : 1;
  }
  return Math.min(index + fence.length, text.length);
};

const stripComments = (text, lineComment, escapes) => {
  let result = "";
  let index = 0;
  while (index < text.length) {
    if (text.startsWith(lineComment, index)) {
      while (index < text.length && text[index] !== "\n") index += 1;
    } else if (text.startsWith("/*", index)) {
      const end = text.indexOf("*/", index + 2);
      index = end < 0 ? text.length : end + 2;
    } else if (text[index] === '"' || text[index] === "'") {
      const end = skipQuoted(text, index, escapes);
      result += text.slice(index, end);
      index = end;
    } else {
      result += text[index];
      index += 1;
    }
  }
  return result;
};

// text[open] 의 괄호와 짝이 맞는 닫는 괄호 위치. 없으면 -1.
const matchBracket = (text, open, escapes = false) => {
  const close = { "(": ")", "{": "}" }[text[open]];
  let depth = 0;
  for (let index = open; index < text.length; index += 1) {
    if (text[index] === '"' || text[index] === "'") {
      index = skipQuoted(text, index, escapes) - 1;
    } else if (text[index] === text[open]) {
      depth += 1;
    } else if (text[index] === close && --depth === 0) {
      return index;
    }
  }
  return -1;
};

// 괄호 밖에서만 나눈다.
const splitTopLevel = (text, separator) => {
  const parts = [];
  let depth = 0;
  let start = 0;
  for (let index = 0; index < text.length; index += 1) {
    const char = text[index];
    if (char === '"' || char === "'") {
      index = skipQuoted(text, index, false) - 1;
    } else if (char === "(") {
      depth += 1;
    } else if (char === ")") {
      depth -= 1;
    } else if (char === separator && depth === 0) {
      parts.push(text.slice(start, index));
      start = index + 1;
    }
  }
  parts.push(text.slice(start));
  return parts.map((part) => part.trim()).filter(Boolean);
};

const sameValues = (left, right) =>
  [...left].sort().join(",") === [...right].sort().join(",");

// ── 요구사항·컨벤션·설계 문서 ──────────────────────────────────────────

const requirements = read("docs/requirements/요구사항정의서.md");
const convention = read("docs/conventions/rest-api-convention.md");
const fileStructureDesign = read(
  "backend/docs/superpowers/specs/2026-07-26-file-directory-structure-design.md",
);
const apiReadme = read("docs/api/README.md");

// 요구사항정의서는 기능과 품질 기준만 적는다. DB 스키마·내부 API·구현 방식은 각 설계·계약 문서가
// 맡으므로, 여기서는 문서 안의 정책과 없앤 정책이 되살아나지 않았는지만 본다.
expect(requirements.includes("총 100MB"), "요구사항에 요청당 총 100MB 제한이 없음");
expect(!requirements.includes("`target_department_id`"), "요구사항에 이전 문의 대상 부서 컬럼이 남아 있음");
expect(!requirements.includes("일정 첨부파일"), "요구사항에 삭제된 일정 첨부파일 정책이 남아 있음");
expect(!requirements.includes("신청 기한"), "요구사항에 삭제된 신청 기한 정책이 남아 있음");
expect(!requirements.includes("북마크"), "요구사항에 삭제된 북마크 정책이 남아 있음");
expect(!/[재휴퇴]직/.test(requirements), "요구사항에 이전 재직·휴직·퇴사 상태가 남아 있음");
expect(!requirements.includes("복구 요청"), "요구사항에 삭제된 복구 요청 정책이 남아 있음");

const requirementIds = [...requirements.matchAll(/^\| ((?:FR|DR|NFR)-[A-Z]+-\d+) \|/gm)].map(
  ([, id]) => id,
);
expect(requirementIds.length > 0, "요구사항 표에서 ID를 읽지 못함");
expect(
  new Set(requirementIds).size === requirementIds.length,
  "현재 요구사항 표에 중복 ID가 있음",
);

checkRequirementReferences(requirementIds, expect);

// 공통 오류 응답 구조는 API README 의 예시가 기준이다. 컨벤션과 Saved Example 을 여기에 맞춰 본다.
let commonErrorFields = [];
try {
  commonErrorFields = Object.keys(
    JSON.parse(apiReadme.match(/공통 오류 응답은 다음 구조를 사용한다\.\s*```json\n([\s\S]*?)\n```/)[1]),
  );
} catch {
  expect(false, "API README에서 공통 오류 응답 예시를 읽지 못함");
}
expect(!convention.includes("document-parses"), "컨벤션에 이전 document-parses API가 남아 있음");
expect(
  convention.includes(commonErrorFields.map((field) => `\`${field}\``).join(", ")),
  "컨벤션의 공통 오류 응답 필드가 API README와 다름",
);
expect(
  convention.includes(
    "오류 응답 본문에는 `requestId`를 포함하지 않고 `X-Request-Id` 응답 헤더로 제공합니다.",
  ),
  "컨벤션에 requestId의 헤더 전용 전달 정책이 명시되지 않음",
);
expect(
  fileStructureDesign.includes("apply-state.json") &&
    !fileStructureDesign.includes("`state.json`"),
  "파일 구조 설계의 작업 상태 파일명이 apply-state.json으로 통일되지 않음",
);
expect(
  fileStructureDesign.includes("요청당 총 100MB"),
  "파일 구조 설계에 첨부파일 총 100MB 제한이 없음",
);

// ── Postman 계약 ──────────────────────────────────────────────────────

const publicCollection = JSON.parse(
  read("docs/api/AJT-Backend-Public-API.postman_collection.json"),
);
const internalCollection = JSON.parse(
  read("docs/api/AJT-FastAPI-Internal-API.postman_collection.json"),
);
const contractExamples = read("docs/api/postman-contract-examples.mjs");

const flattenRequests = (collection) =>
  collection.item.flatMap((folder) =>
    folder.item.map((item) => ({
      folder: folder.name,
      name: item.name,
      method: item.request.method,
      path: item.request.url.raw,
      baseUrl: item.request.url.raw.match(/^\{\{(\w+)\}\}/)?.[1],
      body: item.request.body,
      description: item.request.description ?? "",
      responses: item.response ?? [],
    })),
  );

const publicRequests = flattenRequests(publicCollection);
const internalRequests = flattenRequests(internalCollection);
const findRequest = (requests, method, suffix) =>
  requests.find(
    (item) =>
      item.method === method && item.path.split("?")[0].endsWith(suffix),
  );

// API 수와 공개 계약 버전은 README 「계약 버전」 절이 기준이다. API 를 늘리면 README 만 고친다.
const contractSection =
  apiReadme.split(/^## /m).find((section) => section.startsWith("계약 버전")) ?? "";
const readmeVersion = contractSection.match(/^- 현재 버전: `([^`]+)`/m)?.[1];
const readmeCounts = [...contractSection.matchAll(/^- (.+?): (\d+)개$/gm)].map(
  ([, label, count]) => ({ label, count: Number(count) }),
);
const readmeCount = (matches) =>
  readmeCounts.filter(({ label }) => matches(label)).reduce((sum, { count }) => sum + count, 0);
const isPublicLabel = (label) => label === "공개 API";
const isToAiLabel = (label) => label.startsWith("Spring Boot → FastAPI");
const isToBackendLabel = (label) => label.startsWith("FastAPI → Spring Boot");
const readmePublicCount = readmeCount(isPublicLabel);
const readmeToAiCount = readmeCount(isToAiLabel);
const readmeToBackendCount = readmeCount(isToBackendLabel);

expect(readmeVersion, "API README에서 현재 계약 버전을 읽지 못함");
expect(
  readmePublicCount > 0 && readmeToAiCount > 0 && readmeToBackendCount > 0,
  "API README에서 API 수를 읽지 못함",
);
expect(
  readmeCounts.every(
    ({ label }) => isPublicLabel(label) || isToAiLabel(label) || isToBackendLabel(label),
  ),
  `API README의 API 수 항목을 알아보지 못함: ${readmeCounts.map(({ label }) => label).join(", ")}`,
);
expect(
  publicRequests.length === readmePublicCount,
  `공개 API 수가 README(${readmePublicCount}개)와 다름: ${publicRequests.length}`,
);
// 내부 컬렉션에는 두 방향이 함께 있다. 호출 대상 주소 변수로 방향을 가른다.
const toAiRequests = internalRequests.filter((item) => item.baseUrl === "aiBaseUrl");
const toBackendRequests = internalRequests.filter((item) => item.baseUrl === "backendBaseUrl");
expect(
  toAiRequests.length === readmeToAiCount,
  `Spring Boot → FastAPI 내부 API 수가 README(${readmeToAiCount}개)와 다름: ${toAiRequests.length}`,
);
expect(
  toBackendRequests.length === readmeToBackendCount,
  `FastAPI → Spring Boot 조회 API 수가 README(${readmeToBackendCount}개)와 다름: ${toBackendRequests.length}`,
);
expect(
  toAiRequests.length + toBackendRequests.length === internalRequests.length,
  "내부 API 컬렉션에 aiBaseUrl·backendBaseUrl이 아닌 요청이 있음",
);

// 공개 계약 버전은 README 가, 내부 계약 버전은 생성기 상수가 기준이다. README 「현재 버전」은
// 공개 계약만 적고, 내부 계약은 따로 올린다(AI 서버와만 합의하면 된다).
const generatorVersion = (name) =>
  contractExamples.match(new RegExp(`export const ${name} = "([^"]+)"`))?.[1];
const collectionVariable = (collection, key) =>
  collection.variable?.find((item) => item.key === key)?.value;
for (const [label, collection, expected, expectedSource, generatorName] of [
  ["공개", publicCollection, readmeVersion, "README", "publicContractVersion"],
  ["내부", internalCollection, generatorVersion("internalContractVersion"), "생성기", "internalContractVersion"],
]) {
  expect(
    /^\d+\.\d+\.\d+$/.test(expected ?? ""),
    `${label} API 계약 버전을 ${expectedSource}에서 읽지 못함: ${expected}`,
  );
  for (const [where, actual] of [
    ["컬렉션 contractVersion", collectionVariable(collection, "contractVersion")],
    [`생성기 ${generatorName}`, generatorVersion(generatorName)],
    ["컬렉션 설명", collection.info.description?.match(/개발 계약 v(\d+\.\d+\.\d+)/)?.[1]],
  ]) {
    expect(
      actual === expected,
      `${label} API 계약 버전이 ${expectedSource}(${expected})와 다름 — ${where}: ${actual}`,
    );
  }
}

const publicQuestion = findRequest(publicRequests, "POST", "/api/v1/questions");
const publicQuestionBody = JSON.parse(publicQuestion?.body?.raw ?? "{}");
expect(publicQuestionBody.question, "공개 질문 API에 question이 없음");
expect(!("questionType" in publicQuestionBody), "공개 질문 API가 questionType을 받고 있음");
// conversationId는 "필드 존재"로 검사한다. 첫 질문은 null로 보내야 하므로(값이 있으면 404)
// 값 truthiness가 아니라 키 존재 여부로 판정한다.
expect("conversationId" in publicQuestionBody, "질문 API에 conversationId가 없음");

expect(
  !findRequest(internalRequests, "POST", "/internal/v1/answer-context-selections"),
  "챗봇 2단계 자료 선택 API가 아직 계약에 남아 있음 — 에이전트가 직접 조회한다",
);
expect(
  !findRequest(internalRequests, "POST", "/internal/v1/wiki-context-selections"),
  "위키 2단계 자료 선택 API가 아직 계약에 남아 있음 — 에이전트가 직접 조회한다",
);
for (const [method, suffix, message] of [
  ["GET", "/internal/v1/schedules", "일정 목록 조회 API가 없음"],
  ["GET", "/internal/v1/schedules/:scheduleId", "일정 상세 조회 API가 없음"],
  ["POST", "/internal/v1/answers", "AI 답변 생성 API가 없음"],
  ["POST", "/internal/v1/source-parses", "Wiki·일정 공용 파싱 API가 없음"],
]) {
  expect(findRequest(internalRequests, method, suffix), message);
}
for (const [method, suffix, message] of [
  ["GET", "/api/v1/signup-requests", "가입 요청 목록 API가 없음"],
  ["POST", "/api/v1/signup-requests/:signupApproveId/approve", "가입 승인 API가 없음"],
  ["POST", "/api/v1/signup-requests/:signupRejectId/reject", "가입 거부 API가 없음"],
  ["GET", "/api/v1/signup-departments", "비로그인 가입용 부서 목록 API가 없음"],
  ["GET", "/api/v1/me", "조회 전용 내 정보 API가 없음"],
  ["GET", "/api/v1/inquiry-assignees", "문의 담당자 후보 API가 없음"],
  ["GET", "/api/v1/schedules/:draftScheduleId/source-file", "관리자 일정 원본문서 API가 없음"],
]) {
  expect(findRequest(publicRequests, method, suffix), message);
}
expect(
  !findRequest(
    publicRequests,
    "GET",
    "/api/v1/schedules/:scheduleId/attachments/:attachmentId",
  ),
  "삭제된 일정 첨부파일 API가 남아 있음",
);

const p0PublicEndpoints = [
  ["POST", "/api/v1/auth/login"],
  ["GET", "/api/v1/auth/csrf"],
  ["POST", "/api/v1/auth/logout"],
  ["POST", "/api/v1/auth/signup"],
  ["GET", "/api/v1/signup-departments"],
  ["GET", "/api/v1/me"],
  ["GET", "/api/v1/users"],
  ["POST", "/api/v1/signup-requests/:signupApproveId/approve"],
  ["GET", "/api/v1/departments"],
  ["POST", "/api/v1/documents"],
  ["GET", "/api/v1/ai-jobs/:jobId"],
  ["GET", "/api/v1/wiki-spaces"],
  ["GET", "/api/v1/wiki-categories"],
  ["GET", "/api/v1/wikis"],
  ["GET", "/api/v1/wikis/:wikiId"],
  ["POST", "/api/v1/questions"],
  ["GET", "/api/v1/questions"],
  ["POST", "/api/v1/schedule-sources"],
  ["GET", "/api/v1/schedules"],
  ["POST", "/api/v1/schedules"],
  ["GET", "/api/v1/schedules/:scheduleId"],
  ["GET", "/api/v1/inquiry-assignees"],
  ["POST", "/api/v1/inquiries"],
  ["GET", "/api/v1/inquiries"],
  ["GET", "/api/v1/inquiries/:inquiryId"],
];

// Wiki 변환 오류에만 선택 필드 failureStage 가 붙는다. 허용 값은 README 가 기준이다.
const failureStages =
  apiReadme
    .split("\n")
    .find((line) => line.includes("`failureStage`") && line.includes("값은"))
    ?.match(/값은 (.+?)이며/)?.[1]
    .match(/`[a-z_]+`/g)
    ?.map((value) => value.slice(1, -1)) ?? [];
expect(failureStages.length > 0, "API README에서 failureStage 값을 읽지 못함");

const assertSavedExamples = (requestItem, label) => {
  expect(requestItem, `${label} 요청이 없음`);
  if (!requestItem) return;
  const success = requestItem.responses.find(
    (response) => response.code >= 200 && response.code < 300,
  );
  const error = requestItem.responses.find((response) => response.code >= 400);
  expect(success, `${label} 성공 Saved Example이 없음`);
  expect(error, `${label} 오류 Saved Example이 없음`);
  for (const response of [success, error].filter(Boolean)) {
    try {
      JSON.parse(response.body);
    } catch {
      expect(false, `${label} ${response.name} 본문이 JSON이 아님`);
    }
    expect(
      response.header?.some(
        (header) =>
          header.key.toLowerCase() === "x-request-id" &&
          typeof header.value === "string" &&
          header.value.length > 0,
      ),
      `${label} ${response.name}에 X-Request-Id 응답 헤더가 없음`,
    );
  }
  if (!error || commonErrorFields.length === 0) return;
  let errorBody;
  try {
    errorBody = JSON.parse(error.body);
  } catch {
    return;
  }
  const permitsFailureStage = requestItem.path
    .split("?")[0]
    .endsWith("/internal/v1/wiki-transformations");
  const allowedErrorFields = [
    ...commonErrorFields,
    ...(permitsFailureStage ? ["failureStage"] : []),
  ];
  expect(
    commonErrorFields.every((field) => Object.hasOwn(errorBody, field)) &&
      Object.keys(errorBody).every((field) => allowedErrorFields.includes(field)),
    `${label} 오류 Saved Example의 필드 집합이 공통 오류 응답 구조와 다름`,
  );
  if (permitsFailureStage && Object.hasOwn(errorBody, "failureStage")) {
    expect(
      failureStages.includes(errorBody.failureStage),
      `${label} 오류 Saved Example의 failureStage 값이 유효하지 않음`,
    );
  }
  expect(
    !Object.hasOwn(errorBody, "requestId"),
    `${label} 오류 Saved Example 본문에 금지된 requestId가 있음`,
  );
};

for (const [method, suffix] of p0PublicEndpoints) {
  assertSavedExamples(
    findRequest(publicRequests, method, suffix),
    `P0 공개 ${method} ${suffix}`,
  );
}
for (const requestItem of internalRequests) {
  assertSavedExamples(
    requestItem,
    `P0 내부 ${requestItem.method} ${requestItem.path}`,
  );
}

const parseRawRequestBody = (method, path) => {
  const requestItem = findRequest(internalRequests, method, path);
  expect(requestItem, `${method} ${path} 내부 API가 없음`);
  try {
    return JSON.parse(requestItem.body.raw);
  } catch {
    expect(false, `${method} ${path} 요청 본문이 JSON이 아님`);
    return {};
  }
};

const transformationBody = parseRawRequestBody(
  "POST",
  "/internal/v1/wiki-transformations",
);
expect(
  !("currentIndex" in transformationBody) &&
    !("currentCategories" in transformationBody) &&
    !("selectedWikis" in transformationBody),
  "Wiki 변환 요청이 아직 목차·카테고리·본문을 밀어 보내고 있음 — 에이전트가 직접 조회한다",
);
expect(
  typeof transformationBody.wikiCapability === "string" &&
    typeof transformationBody.scopeVersion === "number",
  "Wiki 변환 요청에 wikiCapability 또는 scopeVersion이 없음",
);
expect(
  transformationBody.changeType === "document_replaced" &&
    typeof transformationBody.removedParsedMarkdown === "string",
  "Wiki 변환 요청에 document_replaced changeType 또는 removedParsedMarkdown이 없음",
);

const editBody = parseRawRequestBody("POST", "/internal/v1/wiki-edits");
expect(
  !("currentWiki" in editBody) && !("evidenceDocuments" in editBody),
  "Wiki 수정 요청이 아직 본문·근거 문서를 밀어 보내고 있음 — 에이전트가 직접 조회한다",
);
expect(
  typeof editBody.wikiCapability === "string" &&
    typeof editBody.scopeVersion === "number",
  "Wiki 수정 요청에 wikiCapability 또는 scopeVersion이 없음",
);

const transformationSuccess = findRequest(
  internalRequests,
  "POST",
  "/internal/v1/wiki-transformations",
)?.responses.find((response) => response.code >= 200 && response.code < 300);
let transformationSuccessBody = {};
try {
  transformationSuccessBody = JSON.parse(transformationSuccess?.body ?? "{}");
} catch {
  // 본문이 JSON 이 아닌 것은 assertSavedExamples 가 이미 알린다.
}
expect(
  Array.isArray(transformationSuccessBody.wikiChanges?.[0]?.evidence),
  "Wiki 변환 성공 Saved Example에 evidence가 없음",
);

const passwordResetRequest = findRequest(
  publicRequests,
  "POST",
  "/api/v1/auth/password-reset-requests",
);
expect(
  passwordResetRequest?.description.includes("`200 OK`") &&
    passwordResetRequest.description.includes(
      "입력한 이메일이 등록되어 있다면 비밀번호 재설정 안내를 전송했습니다.",
    ) &&
    passwordResetRequest.description.includes(
      "이메일 등록 여부와 관계없이 같은 응답을 반환합니다.",
    ),
  "비밀번호 재설정 메일 요청이 200 OK 일반화 메시지 계약과 일치하지 않음",
);
expect(
  !passwordResetRequest?.description.includes("204 No Content"),
  "비밀번호 재설정 메일 요청에 이전 204 No Content 계약이 남아 있음",
);

const scheduleCreate = findRequest(publicRequests, "POST", "/api/v1/schedules");
expect(
  !scheduleCreate?.body?.formdata?.some((item) => item.key === "attachments"),
  "일정 생성 API에 삭제된 attachments가 남아 있음",
);
const scheduleUpdate = findRequest(
  publicRequests,
  "PATCH",
  "/api/v1/schedules/:scheduleId",
);
expect(
  !scheduleUpdate?.body?.formdata?.some(
    (item) => item.key === "attachments" || item.key === "removeAttachmentIds",
  ),
  "일정 수정 API에 삭제된 첨부파일 필드가 남아 있음",
);

const inquiryCreate = findRequest(publicRequests, "POST", "/api/v1/inquiries");
checkInquiryAttachments(requirements, inquiryCreate, path => stripComments(read(path), "//", true), expect);
expect(
  inquiryCreate?.body?.formdata?.some((item) => item.key === "priority"),
  "문의 등록 API에 priority가 없음",
);
expect(
  inquiryCreate?.body?.formdata?.some((item) => item.key === "assigneeId"),
  "문의 등록 API에 assigneeId가 없음",
);
expect(
  !inquiryCreate?.body?.formdata?.some((item) => item.key === "targetDepartmentId"),
  "문의 등록 API에 이전 targetDepartmentId가 남아 있음",
);
expect(
  !JSON.stringify(publicCollection).includes("현재 부서 관리자로"),
  "문의 담당자 후보가 아직 부서 관리자로 제한되어 있음",
);

// ── erd.sql (PostgreSQL) ─────────────────────────────────────────────

const sql = read("docs/db/erd.sql");
const executableSql = stripComments(sql, "--", false);

const sqlTables = new Map(); // 테이블 → { columns: Map(컬럼 → { type, notNull }), primaryKey }
const sqlNames = []; // 제약조건·인덱스 이름
const sqlIndexes = [];
const sqlReferences = [];
const sqlColumnUses = []; // 제약·인덱스가 가리키는 컬럼. 다 읽은 뒤 있는지 본다.
// CHECK 의 IN 목록(allowed)과 CHECK·부분 인덱스의 = 비교, DEFAULT 에 쓴 문자열 값.
const sqlLiterals = [];

const splitNames = (list) => list.split(",").map((name) => name.trim()).filter(Boolean);

const collectLiterals = (table, expression, label) => {
  for (const [, column, negated, list] of expression.matchAll(
    /\b(\w+)\s+(NOT\s+)?IN\s*\(([^()]*)\)/gi,
  )) {
    const values = [...list.matchAll(/'([^']*)'/g)].map(([, value]) => value);
    // NOT IN 은 허용 목록이 아니다.
    if (!negated && values.length > 0) {
      sqlLiterals.push({ table, column, values, label, allowed: true });
    }
  }
  for (const [, column, value] of expression.matchAll(/\b(\w+)\s*(?:=|<>|!=)\s*'([^']*)'/g)) {
    sqlLiterals.push({ table, column, values: [value], label, allowed: false });
  }
};

// 표 수준 제약과 컬럼 줄 안의 제약을 같이 읽는다. ownColumn 은 컬럼 줄일 때 그 컬럼이다.
const collectConstraint = (tableName, table, text, ownColumn) => {
  const name = text.match(/\bCONSTRAINT\s+(\w+)/i)?.[1];
  if (name) sqlNames.push(name);
  const label = name ?? `${tableName}${ownColumn ? `.${ownColumn}` : ""} 제약`;
  const primaryKey = text.match(/\bPRIMARY\s+KEY\s*(?:\(([^)]*)\))?/i);
  if (primaryKey) {
    table.primaryKey = primaryKey[1] ? splitNames(primaryKey[1]) : [ownColumn];
    sqlColumnUses.push({ table: tableName, columns: table.primaryKey, label });
  }
  const unique = text.match(/\bUNIQUE\s*\(([^)]*)\)/i);
  if (unique) sqlColumnUses.push({ table: tableName, columns: splitNames(unique[1]), label });
  const reference = text.match(
    /\b(?:FOREIGN\s+KEY\s*\(([^)]*)\)\s*)?REFERENCES\s+(\w+)\s*(?:\(([^)]*)\))?/i,
  );
  if (reference) {
    const columns = reference[1] ? splitNames(reference[1]) : [ownColumn];
    sqlColumnUses.push({ table: tableName, columns, label });
    sqlReferences.push({
      columns,
      targetTable: reference[2],
      targetColumns: reference[3] ? splitNames(reference[3]) : null,
      label,
    });
  }
  const check = text.match(/\bCHECK\s*\(/i);
  if (check) {
    const open = check.index + check[0].length - 1;
    collectLiterals(tableName, text.slice(open + 1, matchBracket(text, open)), label);
  }
};

const parseCreateTable = (statement) => {
  const match = statement.match(/^CREATE\s+TABLE\s+(IF\s+NOT\s+EXISTS\s+)?(\w+)\s*\(/i);
  if (!match) {
    expect(false, `erd.sql CREATE TABLE 구문을 읽지 못함: ${statement.slice(0, 60)}`);
    return;
  }
  const [, ifNotExists, tableName] = match;
  expect(!ifNotExists, `erd.sql ${tableName} 생성이 기존 테이블을 무시하도록 작성됨`);
  expect(!sqlTables.has(tableName), `erd.sql에서 ${tableName} 테이블을 두 번 만듦`);
  const open = match[0].length - 1;
  const close = matchBracket(statement, open);
  expect(
    close > 0 && statement.slice(close + 1).trim() === "",
    `erd.sql ${tableName} CREATE TABLE의 괄호가 맞지 않거나 뒤에 읽지 못한 구문이 있음`,
  );
  const table = { columns: new Map(), primaryKey: [] };
  sqlTables.set(tableName, table);
  for (const item of splitTopLevel(statement.slice(open + 1, close), ",")) {
    if (/^(CONSTRAINT|PRIMARY|UNIQUE|FOREIGN|CHECK|EXCLUDE)\b/i.test(item)) {
      collectConstraint(tableName, table, item, null);
      continue;
    }
    const column = item.match(/^(\w+)\s+([\s\S]+)$/);
    if (!column) {
      expect(false, `erd.sql ${tableName}의 컬럼 정의를 읽지 못함: ${item}`);
      continue;
    }
    const [, columnName, rest] = column;
    expect(!table.columns.has(columnName), `erd.sql ${tableName}.${columnName} 컬럼이 두 번 있음`);
    const type = rest
      .split(/\s+(?=(?:NOT|NULL|DEFAULT|GENERATED|PRIMARY|UNIQUE|REFERENCES|CHECK|CONSTRAINT|COLLATE)\b)/i)[0]
      .replace(/\s+/g, " ")
      .toUpperCase();
    table.columns.set(columnName, {
      type,
      notNull: /\bNOT\s+NULL\b|\bPRIMARY\s+KEY\b/i.test(rest),
    });
    const defaultValue = rest.match(/\bDEFAULT\s+'([^']*)'/i)?.[1];
    if (defaultValue !== undefined) {
      sqlLiterals.push({
        table: tableName,
        column: columnName,
        values: [defaultValue],
        label: `${tableName}.${columnName} DEFAULT`,
        allowed: false,
      });
    }
    collectConstraint(tableName, table, rest, columnName);
  }
};

const parseCreateIndex = (statement) => {
  const match = statement.match(
    /^CREATE\s+(UNIQUE\s+)?INDEX\s+(?:IF\s+NOT\s+EXISTS\s+)?(\w+)\s+ON\s+(?:ONLY\s+)?(\w+)\s*(?:USING\s+\w+\s*)?\(/i,
  );
  if (!match) {
    expect(false, `erd.sql CREATE INDEX 구문을 읽지 못함: ${statement.slice(0, 60)}`);
    return;
  }
  const [, unique, name, tableName] = match;
  const open = match[0].length - 1;
  const close = matchBracket(statement, open);
  // 식 인덱스(`lower(name)` 등)는 컬럼 이름이 아니라 건너뛴다.
  const columns = splitTopLevel(statement.slice(open + 1, close), ",")
    .filter((part) => /^\w+/.test(part) && !/^\w+\s*\(/.test(part))
    .map((part) => part.match(/^\w+/)[0]);
  const rest = close > 0 ? statement.slice(close + 1).trim() : "";
  const where = rest.match(/^WHERE\s+([\s\S]+)$/i)?.[1];
  expect(close > 0 && (rest === "" || where), `erd.sql ${name} 인덱스 구문을 끝까지 읽지 못함`);
  sqlNames.push(name);
  sqlIndexes.push({ name, table: tableName, columns, unique: Boolean(unique) });
  sqlColumnUses.push({ table: tableName, columns, label: name });
  if (where) collectLiterals(tableName, where, name);
};

// erd.sql 은 빈 DB 에 처음 한 번 돌리는 스키마다. 지우거나 자료를 넣는 구문은 두지 않고,
// 읽지 못한 구문도 실패로 본다 — 모르는 형식이면 그 안의 FK·컬럼을 검사하지 못한다.
for (const statement of splitTopLevel(executableSql, ";")) {
  const head = statement.replace(/\s+/g, " ");
  if (/^(DROP|TRUNCATE|DELETE|INSERT|UPDATE)\b/i.test(head)) {
    expect(false, `erd.sql에 금지된 파괴적 구문 또는 초기 데이터 삽입이 있음: ${head.slice(0, 60)}`);
  } else if (/^CREATE TABLE\b/i.test(head)) {
    parseCreateTable(statement);
  } else if (/^CREATE (UNIQUE )?INDEX\b/i.test(head)) {
    parseCreateIndex(statement);
  } else if (!/^CREATE EXTENSION\b/i.test(head)) {
    expect(false, `erd.sql에서 읽지 못한 구문: ${head.slice(0, 60)}`);
  }
}

const mysqlLeftover = executableSql.match(
  /`|\bENGINE\s*=|\bAUTO_INCREMENT\b|\bUNSIGNED\b|\bDATETIME\b|\bTINYINT\b|\b(?:MEDIUM|LONG)TEXT\b|\bENUM\s*\(|\bAS\s+ENUM\b|\bON\s+UPDATE\s+CURRENT_TIMESTAMP/i,
);
expect(!mysqlLeftover, `erd.sql에 MySQL 문법이 남아 있음: ${mysqlLeftover?.[0]}`);

for (const { table, columns, label } of sqlColumnUses) {
  const tableColumns = sqlTables.get(table)?.columns;
  expect(tableColumns, `erd.sql ${label}: ${table} 테이블이 없음`);
  for (const column of tableColumns ? columns : []) {
    expect(tableColumns.has(column), `erd.sql ${label}: ${table}.${column} 컬럼이 없음`);
  }
}
for (const { table, column, label } of sqlLiterals) {
  expect(
    sqlTables.get(table)?.columns.has(column),
    `erd.sql ${label}: ${table}.${column} 컬럼이 없음`,
  );
}
for (const { columns, targetTable, targetColumns, label } of sqlReferences) {
  const target = sqlTables.get(targetTable);
  expect(target, `erd.sql ${label}: 존재하지 않는 FK 대상 테이블 ${targetTable}`);
  if (!target) continue;
  const referenced = targetColumns ?? target.primaryKey;
  expect(
    referenced.length === columns.length,
    `erd.sql ${label}: FK 컬럼 수와 대상 컬럼 수가 다름`,
  );
  for (const column of referenced) {
    expect(target.columns.has(column), `erd.sql ${label}: 존재하지 않는 FK 대상 ${targetTable}.${column}`);
  }
}

const duplicateNames = sqlNames.filter((name, index) => sqlNames.indexOf(name) !== index);
expect(duplicateNames.length === 0, `erd.sql 제약조건·인덱스 이름이 중복됨: ${duplicateNames.join(", ")}`);
// PostgreSQL 은 63자를 넘는 이름을 말없이 잘라, 잘린 이름끼리 부딪칠 수 있다.
const longNames = sqlNames.filter((name) => name.length > 63);
expect(longNames.length === 0, `erd.sql 제약조건·인덱스 이름이 63자를 넘음: ${longNames.join(", ")}`);

// erd.sql 머리말대로 시각은 모두 UTC TIMESTAMP(6) 이다.
for (const [tableName, { columns }] of sqlTables) {
  for (const [columnName, { type }] of columns) {
    if (/^(TIMESTAMP|DATETIME)/.test(type) || columnName.endsWith("_at")) {
      expect(type === "TIMESTAMP(6)", `erd.sql ${tableName}.${columnName}이 TIMESTAMP(6)이 아님: ${type}`);
    }
  }
}
// 머리말대로 DB 의 열거값은 대문자 snake_case 다.
for (const { label, values, allowed } of sqlLiterals) {
  if (!allowed) continue;
  const invalid = values.filter((value) => !/^[A-Z][A-Z0-9_]*$/.test(value));
  expect(invalid.length === 0, `erd.sql ${label} 열거값이 대문자 snake_case가 아님: ${invalid.join(", ")}`);
}

// 기능이 기대는 컬럼 모양과 없앤 컬럼. 문자열 길이 외의 타입·NULL 여부는 여기서 본다.
const sqlColumn = (table, column) => sqlTables.get(table)?.columns.get(column);
for (const [table, column, type, notNull] of [
  ["member", "password_hash", null, true],
  ["member", "signup_status", "VARCHAR(30)", true],
  ["inquiry", "assignee_id", "BIGINT", true],
  ["ai_question", "conversation_key", "VARCHAR(100)", true],
  // 질문 유형은 AI 가 답한 뒤에 정해진다.
  ["ai_question", "question_type", "VARCHAR(30)", false],
]) {
  const actual = sqlColumn(table, column);
  expect(
    actual && (type === null || actual.type === type) && actual.notNull === notNull,
    `erd.sql ${table}.${column}이 ${type ?? ""} ${notNull ? "NOT NULL" : "NULL"}이 아님`,
  );
}
expect(
  sqlIndexes.some(
    ({ table, columns }) =>
      table === "ai_question" && columns.join(",") === "member_id,conversation_key,created_at",
  ),
  "erd.sql에 멀티턴 질문 조회 인덱스가 없음",
);
expect(
  [...sqlTables.values()].every(({ columns }) => !columns.has("target_department_id")),
  "erd.sql에 이전 target_department_id가 남아 있음",
);
expect(!sqlColumn("schedule", "attachment_refs"), "일정에서 제거한 attachment_refs가 erd.sql에 남아 있음");

// ── 엔티티 ↔ erd.sql ─────────────────────────────────────────────────
// 백엔드 테스트는 엔티티로 스키마를 만들어 돌기 때문에 erd.sql 과 어긋나도 통과한다.
// 실서버에서만 터지는 그 어긋남을 여기서 잡는다. VARCHAR 길이는 명시한 물리명 또는 Spring 기본 이름을 쓴다.

const javaRoot = "backend/src/main/java";
const javaSources = new Map(); // 경로 → 주석을 지운 소스
const walk = (directory) => {
  for (const entry of readdirSync(directory, { withFileTypes: true })) {
    const path = join(directory, entry.name);
    if (entry.isDirectory()) walk(path);
    else if (entry.name.endsWith(".java")) javaSources.set(path, stripComments(read(path), "//", true));
  }
};
walk(javaRoot);

// 중첩 어노테이션(@UniqueConstraint 등)을 걷어낸 인자에서 key = "값" 을 읽는다.
const topLevelArgs = (args) => {
  let previous;
  let current = args;
  do {
    previous = current;
    current = current.replace(/@[\w.]+\s*\([^()]*\)/g, "");
  } while (current !== previous);
  return current;
};
const argValue = (args, key) =>
  topLevelArgs(args).match(new RegExp(`\\b${key}\\s*=\\s*"([^"]*)"`))?.[1];
const nestedAnnotations = (args, name) =>
  [...args.matchAll(new RegExp(`@(?:[\\w.]+\\.)?${name}\\s*\\(([^()]*)\\)`, "g"))].map(
    ([, nested]) => nested,
  );

// 맨 앞의 어노테이션들과 나머지 선언을 나눈다.
const splitAnnotations = (text) => {
  const annotations = [];
  let rest = text.trimStart();
  for (let match; (match = rest.match(/^@([\w.]+)\s*/)); ) {
    rest = rest.slice(match[0].length);
    let args = "";
    if (rest.startsWith("(")) {
      const close = matchBracket(rest, 0, true);
      args = rest.slice(1, close);
      rest = rest.slice(close + 1);
    }
    annotations.push({ name: match[1].split(".").pop(), args });
    rest = rest.trimStart();
  }
  return { annotations, declaration: rest };
};

// 클래스 본문을 멤버 단위로 나눈다. 블록이 있는 멤버(메서드·중첩 클래스)는 필드가 아니다.
const classMembers = (body) => {
  const members = [];
  let start = 0;
  let depth = 0;
  for (let index = 0; index < body.length; index += 1) {
    const char = body[index];
    if (char === '"' || char === "'") {
      index = skipQuoted(body, index, true) - 1;
    } else if (char === "(") {
      depth += 1;
    } else if (char === ")") {
      depth -= 1;
    } else if (char === "{" && depth === 0) {
      index = matchBracket(body, index, true);
      start = index + 1;
    } else if (char === ";" && depth === 0) {
      members.push(body.slice(start, index));
      start = index + 1;
    }
  }
  return members;
};

const entities = [];
const entityTableUses = [];
const entityColumnUses = [];
const enumFields = [];
const checkedLengths = new Set();

// @Column은 길이를 생략하면 255다. 같은 클래스의 정수 상수도 해석한다.
const columnLength = (args, source) => {
  const token = args.match(/\blength\s*=\s*([^,]+)/)?.[1].trim() ?? "255";
  const literal = /^[A-Za-z_]\w*$/.test(token)
    ? source.match(new RegExp(String.raw`\bint\s+${token}\s*=\s*([\d_]+)\s*;`))?.[1]
    : token;
  return literal && /^[\d_]+$/.test(literal) ? Number(literal.replaceAll("_", "")) : null;
};

for (const [path, source] of javaSources) {
  if (!/@Entity\b/.test(source)) continue;
  const classMatch = source.match(/\bclass\s+(\w+)[^{]*\{/);
  if (!classMatch) continue;
  const className = classMatch[1];
  const tableAnnotation = source.slice(0, classMatch.index).match(/@Table\s*\(/);
  if (!tableAnnotation) continue;
  const tableOpen = tableAnnotation.index + tableAnnotation[0].length - 1;
  const tableArgs = source.slice(tableOpen + 1, matchBracket(source, tableOpen, true));
  const tableName = argValue(tableArgs, "name");
  if (!tableName) continue;
  entities.push({ className, tableName });
  entityTableUses.push({ table: tableName, where: className });
  for (const nested of nestedAnnotations(tableArgs, "UniqueConstraint")) {
    const columns = nested.match(/columnNames\s*=\s*\{([^}]*)\}|columnNames\s*=\s*("[^"]*")/);
    for (const [, column] of (columns?.[1] ?? columns?.[2] ?? "").matchAll(/"([^"]*)"/g)) {
      entityColumnUses.push({ table: tableName, column, where: `${className} @UniqueConstraint` });
    }
  }

  const bodyOpen = classMatch.index + classMatch[0].length - 1;
  const body = source.slice(bodyOpen + 1, matchBracket(source, bodyOpen, true));
  for (const member of classMembers(body)) {
    const { annotations, declaration } = splitAnnotations(member);
    const field = declaration
      .split("=")[0]
      .trim()
      .match(/^((?:(?:private|protected|public|static|final|transient|volatile)\s+)*)([\w.$]+(?:\s*<[\s\S]*>)?(?:\s*\[\s*\])*)\s+(\w+)$/);
    if (!field) continue;
    const [, modifiers, type, fieldName] = field;
    const annotation = (name) => annotations.find((item) => item.name === name);
    if (/\b(static|transient)\b/.test(modifiers) || annotation("Transient")) continue;
    const where = `${className}.${fieldName}`;

    // @ElementCollection 의 @Column·joinColumns 는 엔티티 테이블이 아니라 그 컬렉션 테이블의 컬럼이다.
    const collection = annotation("CollectionTable") ?? annotation("JoinTable");
    const columnTable = collection ? argValue(collection.args, "name") : tableName;
    if (!columnTable) continue;
    if (collection) {
      entityTableUses.push({ table: columnTable, where });
      for (const nested of nestedAnnotations(collection.args, "JoinColumn")) {
        const column = argValue(nested, "name");
        if (column) entityColumnUses.push({ table: columnTable, column, where });
      }
    }
    const columnName = annotation("Column") && argValue(annotation("Column").args, "name");
    if (columnName) entityColumnUses.push({ table: columnTable, column: columnName, where });
    // @OneToMany 의 @JoinColumn 은 상대 테이블의 컬럼이라 여기서 보지 않는다.
    const joinColumnName =
      annotation("JoinColumn") && !annotation("OneToMany") && argValue(annotation("JoinColumn").args, "name");
    if (joinColumnName) entityColumnUses.push({ table: tableName, column: joinColumnName, where });

    // Spring의 기본 물리명 규칙으로 단순 camelCase 필드를 대응한다.
    const physicalName = columnName ?? fieldName.replace(/([a-z0-9])([A-Z])/g, "$1_$2").toLowerCase();
    const sqlType = sqlColumn(columnTable, physicalName)?.type;
    const varchar = sqlType?.match(/^VARCHAR\s*\(\s*(\d+)\s*\)$/);
    const enumerated = annotation("Enumerated");
    const stringCollection = collection && /<\s*String\s*>$/.test(type);
    if (varchar && (type === "String" || enumerated || stringCollection)) {
      const actual = columnLength(annotation("Column")?.args ?? "", source);
      const key = `${columnTable}.${physicalName}`;
      expect(actual === Number(varchar[1]),
        `${key}: ERD ${sqlType}, ${where} @Column length=${actual ?? "해석 실패"}`);
      checkedLengths.add(key);
    }
    if (enumerated && /\bSTRING\b/.test(enumerated.args)) {
      // 이름을 적지 않은 컬럼은 필드 이름이 소문자 한 단어일 때만 그대로 쓴다. 어느 명명 전략이든 같은 이름이 된다.
      const column = columnName ?? (/^[a-z][a-z0-9]*$/.test(fieldName) ? fieldName : null);
      const enumType = type.replace(/^[\s\S]*<\s*([\w.]+)\s*>$/, "$1").split(".").pop();
      const imported = source.match(new RegExp(`^import\\s+([\\w.]+)\\.${enumType}\\s*;`, "m"))?.[1];
      const enumPath = imported
        ? join(javaRoot, ...imported.split("."), `${enumType}.java`)
        : join(dirname(path), `${enumType}.java`);
      enumFields.push({ table: columnTable, column, enumType, enumPath, where });
    }
  }
}

expect(entities.length > 0, `${javaRoot}에서 @Entity·@Table 엔티티를 읽지 못함`);
for (const { table, where } of entityTableUses) {
  expect(sqlTables.has(table), `${where}: erd.sql에 ${table} 테이블이 없음`);
}
for (const { table, column, where } of entityColumnUses) {
  expect(
    !sqlTables.has(table) || sqlTables.get(table).columns.has(column),
    `${where}: erd.sql의 ${table}에 ${column} 컬럼이 없음`,
  );
}
// 테이블 수를 적어 두지 않고, erd.sql 의 테이블을 모두 엔티티가 쓰는지로 목록을 맞춘다.
const mappedTables = new Set(entityTableUses.map(({ table }) => table));
for (const [table, definition] of sqlTables) {
  for (const [name, { type }] of definition.columns) {
    const key = `${table}.${name}`;
    // document.description은 ERD에만 남아 있고 Document에는 매핑이 없다.
    if (type.startsWith("VARCHAR") && key !== "document.description") {
      expect(checkedLengths.has(key), `${key}: ERD ${type}에 대응하는 JPA 길이 매핑을 확인할 수 없음`);
    }
  }
  expect(mappedTables.has(table), `erd.sql의 ${table} 테이블을 쓰는 엔티티가 없음`);
}

// 제약 이름으로 위반을 가려내는 코드가 있다(예: DocumentDuplicates). 이름이 erd.sql 과 다르면
// 테스트(엔티티로 만든 스키마)에서는 맞고 실서버에서는 위반을 알아보지 못한다.
const sqlNameSet = new Set(sqlNames);
for (const [path, source] of javaSources) {
  for (const [, name] of source.matchAll(/"((?:uk|fk|chk|idx|ft|pk)_[a-z0-9_]+)"/g)) {
    expect(sqlNameSet.has(name), `${path}: erd.sql에 없는 제약·인덱스 이름 ${name}`);
  }
}

// ── CHECK 열거값 ↔ Java enum ──────────────────────────────────────────
// enum 에 값을 더하고 CHECK 를 안 고치면 테스트는 모두 통과하고 실서버에서만 DB 가 거부한다.
// 애플리케이션에는 409 로만 보여 원인이 감춰졌다(S15P11B106-205).

const javaEnumConstants = (path) => {
  if (!existsSync(path)) return null;
  const source = stripComments(read(path), "//", true);
  const open = source.match(/\benum\s+\w+[^{]*\{/);
  if (!open) return null;
  let section = "";
  let depth = 0;
  for (let index = open.index + open[0].length; index < source.length; index += 1) {
    const char = source[index];
    if (char === '"' || char === "'") {
      const end = skipQuoted(source, index, true);
      section += source.slice(index, end);
      index = end - 1;
      continue;
    }
    if (depth === 0 && (char === ";" || char === "}")) break;
    if (char === "(") depth += 1;
    if (char === ")") depth -= 1;
    section += char;
  }
  return splitTopLevel(section, ",").map((constant) =>
    constant.replace(/\([\s\S]*\)$/, "").trim().split(/\s+/).pop(),
  );
};

const enumFieldByColumn = new Map(
  enumFields.filter(({ column }) => column).map((field) => [`${field.table}.${field.column}`, field]),
);
let enumCheckCount = 0;
for (const { table, column, values, label, allowed } of sqlLiterals) {
  const field = enumFieldByColumn.get(`${table}.${column}`);
  if (!field) {
    // IN 목록이 있는데 맞춰 볼 enum 이 없으면, 값이 어긋나도 알 길이 없다.
    expect(!allowed, `erd.sql ${label}: ${table}.${column} CHECK 열거값과 맞춰 볼 EnumType.STRING 필드가 없음`);
    continue;
  }
  const constants = javaEnumConstants(field.enumPath);
  expect(constants, `${field.where}: ${field.enumPath}에서 enum 상수를 읽지 못함`);
  if (!constants) continue;
  if (allowed) {
    enumCheckCount += 1;
    expect(
      sameValues(values, constants),
      `${label} CHECK 값과 ${field.enumType}이 다름 — SQL [${[...values].sort()}] vs enum [${[...constants].sort()}]`,
    );
  } else {
    const unknown = values.filter((value) => !constants.includes(value));
    expect(unknown.length === 0, `erd.sql ${label}: ${table}.${column}의 ${unknown.join(", ")}가 ${field.enumType}에 없음`);
  }
}

// ── 변경 SQL ─────────────────────────────────────────────────────────

const changesDirectory = "docs/db/changes";
for (const file of readdirSync(changesDirectory).filter((name) => name.endsWith(".sql"))) {
  const firstLine = read(join(changesDirectory, file))
    .split("\n")
    .map((line) => line.trim())
    .find(Boolean);
  expect(
    /^--\s*\S/.test(firstLine ?? ""),
    `${changesDirectory}/${file}: 첫 줄에 바꾸는 이유를 적은 -- 주석이 없음`,
  );
}

// ── 옛 ERDCloud 스냅숏 ───────────────────────────────────────────────
// MySQL 시절 것이라 더 고치지 않는다. erd.sql 과 비교하지 않고, 파일 안의 ID·관계가 깨지지 않았는지만 본다.

const erd = JSON.parse(read("docs/db/erd-snapshot.json"));
const erdEntityByName = new Map(erd.entityData.map((entity) => [entity.pName, entity]));
const erdEntityById = new Map(erd.entityData.map((entity) => [entity._id, entity]));
expect(erdEntityByName.size === erd.entityData.length, "ERD 테이블 물리명이 중복됨");
expect(erdEntityById.size === erd.entityData.length, "ERD 엔터티 ID가 중복됨");
const erdFieldIds = new Set();
for (const entity of erd.entityData) {
  for (const item of [...entity.keys.pks, ...entity.fields]) {
    expect(!erdFieldIds.has(item._id), `ERD 필드 ID가 중복됨: ${item._id}`);
    erdFieldIds.add(item._id);
    if (item.relEntity === null) continue;
    const targetEntity = erdEntityById.get(item.relEntity);
    expect(targetEntity, `ERD 관계 대상 엔터티가 없음: ${entity.pName}.${item.pName}`);
    expect(
      targetEntity &&
        [...targetEntity.keys.pks, ...targetEntity.fields].some(
          (target) => target._id === item.relFieldId,
        ),
      `ERD 관계 대상 필드가 없음: ${entity.pName}.${item.pName}`,
    );
  }
}

if (failures.length) {
  console.error(`Artifact consistency validation failed (${failures.length})`);
  failures.forEach((failure) => console.error(`- ${failure}`));
  process.exit(1);
}

console.log(
  `Artifact consistency validation passed: ${sqlTables.size} tables, ${entities.length} entities, ${checkedLengths.size} VARCHAR lengths, ${enumCheckCount} enum CHECKs, ${publicRequests.length} public APIs, ${internalRequests.length} internal APIs`,
);
