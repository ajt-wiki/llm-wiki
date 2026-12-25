import { existsSync, readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";

// 현재 보장하는 연속 ID 범위. 신설은 허용하고, 폐기 시 이 목록도 검토한다.
// 개수만 비교하면 마지막 항목 삭제나 다른 번호로의 교체를 놓친다.
const requiredThrough = {
  "FR-USR": 6, "FR-ACL": 7, "FR-DOC": 8, "FR-AI": 7,
  "FR-WIKI": 6, "FR-QNA": 5, "FR-SCH": 6, "FR-INQ": 5,
  "NFR-SEC": 3, "NFR-AI": 2, "NFR-REL": 2, "NFR-PERF": 2,
  "NFR-LOG": 1, "NFR-MNT": 1, "NFR-CMP": 1,
};

// 당시 설계 기록과 실험 데이터는 현행 규칙이 아니다. 코드와 현행 문서만 읽는다.
function* activeFiles(directory) {
  if (!existsSync(directory)) return;
  for (const entry of readdirSync(directory, { withFileTypes: true })) {
    const path = join(directory, entry.name);
    if (entry.isDirectory() && !["__pycache__", "node_modules", "superpowers"].includes(entry.name)) {
      yield* activeFiles(path);
    } else if (entry.isFile() && /\.(md|mjs|js|jsx|java|py|sql)$/.test(path)) {
      yield path;
    }
  }
}

export function checkRequirementReferences(ids, expect) {
  const current = new Set(ids);
  for (const [prefix, last] of Object.entries(requiredThrough)) {
    for (let n = 1; n <= last; n++) {
      const id = prefix + "-" + String(n).padStart(3, "0");
      expect(current.has(id), `요구사항정의서에 ${id} 누락`);
    }
  }
  const files = ["AGENTS.md", "README.md", "docs/document-state.md", "docs/db/erd.sql"];
  for (const module of ["frontend", "backend", "ai"]) {
    files.push(module + "/AGENTS.md", module + "/README.md", ...activeFiles(module + "/src"));
  }
  for (const dir of ["docs/requirements", "docs/api", "docs/conventions", "ai/tests"]) {
    files.push(...activeFiles(dir));
  }
  for (const path of files) {
    if (!existsSync(path)) continue;
    const lines = readFileSync(path, "utf8").split("\n");
    for (const [index, line] of lines.entries()) {
      for (const [, historical, id] of line.matchAll(/(구판 |legacy )?\b((?:N?FR-[A-Z]+|DR)-\d+)\b/g)) {
        if (historical) continue;
        expect(current.has(id), `${path}:${index + 1} 현행 요구사항에 없는 참조 ${id}`);
      }
    }
  }
}

// JS/Java를 실행하지 않고 정수 리터럴 및 바이트 환산 곱셈만 읽는다.
function constant(source, name) {
  const expression = source.match(new RegExp(String.raw`\b${name}\s*=\s*([^;\n]+)`))?.[1].trim();
  if (!expression || !/^\d[\d_]*[Ll]?(?:\s*\*\s*\d[\d_]*[Ll]?)*$/.test(expression)) return;
  return expression.replace(/[_Ll]/g, "").split("*").reduce((n, part) => n * Number(part), 1);
}

function parsePolicy(text) {
  const match = text?.match(/([A-Za-z]+(?:\s*,\s*[A-Za-z]+)+)[^\n]*?최대\s*(\d+)개,\s*파일당\s*(\d+)MB,\s*총\s*(\d+)MB/i);
  if (!match) return;
  const [, formats, count, size, total] = match;
  return { formats: formats.toLowerCase().split(/\s*,\s*/).sort().join(","),
    count: Number(count), size: Number(size) * 1024 ** 2, total: Number(total) * 1024 ** 2 };
}

export function checkInquiryAttachments(requirements, request, readSource, expect) {
  const row = requirements.split("\n").find(line => /^\|\s*FR-INQ-001\s*\|/.test(line));
  const policy = parsePolicy(row);
  if (!policy) return expect(false, "FR-INQ-001 첨부 형식·개수·파일당/총 용량을 읽지 못함");
  const compare = (label, key, actual) => {
    expect(actual === policy[key],
      `FR-INQ-001 ${label} ${key}: 요구사항 ${policy[key]}, 실제 ${actual ?? "읽기 실패"}`);
  };
  const parts = request?.body?.formdata?.find(item => item.key === "attachments");
  const description = request?.description.split("\n").find(line => line.includes("`attachments`"));
  for (const [label, text] of [["form-data", parts?.description], ["본문", description]]) {
    const parsed = parsePolicy(text);
    for (const key of Object.keys(policy)) compare(`POST /inquiries attachments ${label}`, key, parsed?.[key]);
  }

  const enums = readSource("frontend/src/shared/constants/enums.js");
  const page = readSource("frontend/src/features/inquiry/pages/CreateInquiryPage.jsx");
  const dto = readSource("backend/src/main/java/com/ajt/backend/domain/inquiry/dto/InquiryCreateRequest.java");
  const formats = enums.match(/INQUIRY_IMAGE\s*:\s*Object\.freeze\(\[([^\]]*)\]/)?.[1];
  const mimeMap = dto.match(/ALLOWED_MIME_TYPES\s*=\s*Map\.of\(([\s\S]*?)\)\s*;/)?.[1];
  const extensions = (source, pattern) => source && Array.from(source.matchAll(pattern), m => m[1]).sort().join(",");
  compare("enums.js INQUIRY_IMAGE", "formats", extensions(formats, /['"](\w+)['"]/g));
  compare("InquiryCreateRequest.java ALLOWED_MIME_TYPES", "formats", extensions(mimeMap, /"(\w+)"\s*,\s*List\.of/g));
  compare("enums.js INQUIRY_ATTACHMENT_MAX_COUNT", "count", constant(enums, "INQUIRY_ATTACHMENT_MAX_COUNT"));
  compare("enums.js MAX_FILE_SIZE_BYTES", "size", constant(enums, "MAX_FILE_SIZE_BYTES"));
  compare("CreateInquiryPage.jsx MAX_TOTAL_SIZE", "total", constant(page, "MAX_TOTAL_SIZE"));
  compare("InquiryCreateRequest.java MAX_FILE_COUNT", "count", constant(dto, "MAX_FILE_COUNT"));
  compare("InquiryCreateRequest.java MAX_FILE_SIZE", "size", constant(dto, "MAX_FILE_SIZE"));
  compare("InquiryCreateRequest.java MAX_TOTAL_SIZE", "total", constant(dto, "MAX_TOTAL_SIZE"));
}
