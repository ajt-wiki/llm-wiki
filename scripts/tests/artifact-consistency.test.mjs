import { after, test } from "node:test";
import assert from "node:assert/strict";
import { cpSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { spawnSync } from "node:child_process";

// 실제 검사기를 격리된 사본에 실행한다. 원본 작업 트리는 건드리지 않는다.
const root = mkdtempSync(join(tmpdir(), "ajt-consistency-"));
after(() => rmSync(root, { recursive: true, force: true }));
const requirements = "docs/requirements/요구사항정의서.md";
const enums = "frontend/src/shared/constants/enums.js";
const page = "frontend/src/features/inquiry/pages/CreateInquiryPage.jsx";
const domain = "backend/src/main/java/com/ajt/backend/domain";
const contract = "docs/api/AJT-Backend-Public-API.postman_collection.json";
for (const path of [
  "AGENTS.md", "docs/api", "docs/conventions", "docs/db", "docs/requirements",
  "backend/docs/superpowers/specs/2026-07-26-file-directory-structure-design.md",
  "backend/src/main/java", enums, page,
]) cpSync(path, join(root, path), { recursive: true });

function check() {
  const result = spawnSync(process.execPath, [resolve("scripts/validate-artifact-consistency.mjs")],
    { cwd: root, encoding: "utf8" });
  assert.ifError(result.error);
  return result;
}

test("현행 산출물과 명시된 구판 참조는 통과한다", () => {
  const path = join(root, "AGENTS.md");
  const original = readFileSync(path, "utf8");
  try {
    writeFileSync(path, original + "\n구판 DR-030, legacy FR-WIKI-014\n");
    const result = check();
    assert.equal(result.status, 0, result.stderr);
  } finally {
    writeFileSync(path, original);
  }
});

function reject(name, file, pattern, replacement, diagnostic) {
  test(name, () => {
    const path = join(root, file);
    const original = readFileSync(path, "utf8");
    const modified = original.replace(pattern, replacement);
    assert.notEqual(modified, original, "결함 삽입 위치를 찾지 못함");
    try {
      writeFileSync(path, modified);
      const result = check();
      assert.equal(result.status, 1, result.stdout);
      assert.match(result.stderr, diagnostic);
    } finally {
      writeFileSync(path, original);
    }
  });
}

reject("마지막 요구사항을 지워도 검출", requirements, /^\| FR-INQ-005 .*$/m, "", /FR-INQ-005/);
reject("현재 문서의 없는 번호", "AGENTS.md", /$/, "\nFR-INQ-999", /AGENTS.md:\d+.*FR-INQ-999/);
reject("구판 표시 없는 데이터 규칙", enums, /$/, "\n// DR-030", /enums.js:\d+.*DR-030/);
reject("문의 첨부 수량 변경", requirements, /(FR-INQ-001 .*최대 )5개/, (_, prefix) => prefix + "3개", /FR-INQ-001.*3.*5/);
reject("프론트 확장자 누락", enums, "'jpg', 'jpeg'", "'jpg'", /FR-INQ-001.*enums.js.*jpeg/i);
reject("프론트 총 용량 변경", page, "MAX_TOTAL_SIZE = 100", "MAX_TOTAL_SIZE = 80", /FR-INQ-001.*MAX_TOTAL_SIZE/);
reject("백엔드 파일 한도 변경", domain + "/inquiry/dto/InquiryCreateRequest.java",
  "MAX_FILE_SIZE = 20L", "MAX_FILE_SIZE = 25L", /FR-INQ-001.*MAX_FILE_SIZE/);
reject("계약의 첨부 개수 변경", contract, "JPEG. 최대 5개", "JPEG. 최대 8개", /FR-INQ-001.*attachments/);
reject("입력 제한과 저장 길이 혼동", domain + "/inquiry/Inquiry.java",
  "length = 200", "length = 100", /inquiry.title.*200.*100/);
reject("열 길이 지정 누락", domain + "/inquiry/Inquiry.java",
  ", length = 200", "", /inquiry.title.*200.*255/);
reject("상수로 지정한 길이 변경", domain + "/wiki/model/WikiCategory.java",
  "NAME_MAX_LENGTH = 50", "NAME_MAX_LENGTH = 49", /wiki_category.name.*50.*49/);
reject("컬렉션 테이블의 문자열 길이", domain + "/schedule/model/Schedule.java",
  /(@CollectionTable\(name = "schedule_space"[^\n]*\n\s*@Column\([^\n]*length = )255/, (_, prefix) => prefix + "120", /schedule_space.scope_key.*255.*120/);
reject("열 이름을 잘못 바꿔도 검사에서 빠지지 않는다", domain + "/inquiry/Inquiry.java",
  "private String title;", "private String typoTitle;", /inquiry.title/);
reject("한글 조사가 붙은 잘못된 참조", "AGENTS.md",
  /$/, "\nFR-INQ-999와 같은 번호", /FR-INQ-999/);

test("문의 수량을 모든 계층에서 함께 바꾸면 통과한다", () => {
  const changes = [
    [requirements, /(FR-INQ-001 .*최대 )\d+개/, (_, prefix) => prefix + "4개"],
    [contract, /최대 5개/g, "최대 4개"],
    [enums, "INQUIRY_ATTACHMENT_MAX_COUNT = 5", "INQUIRY_ATTACHMENT_MAX_COUNT = 4"],
    [domain + "/inquiry/dto/InquiryCreateRequest.java", "MAX_FILE_COUNT = 5", "MAX_FILE_COUNT = 4"],
  ];
  const originals = new Map();
  try {
    for (const [file, pattern, replacement] of changes) {
      const path = join(root, file);
      const source = readFileSync(path, "utf8");
      originals.set(path, source);
      const updated = source.replace(pattern, replacement);
      assert.notEqual(updated, source, file);
      writeFileSync(path, updated);
    }
    const result = check();
    assert.equal(result.status, 0, result.stderr);
  } finally {
    for (const [path, source] of originals) writeFileSync(path, source);
  }
});
