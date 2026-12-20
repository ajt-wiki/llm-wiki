package com.ajt.backend.global.error;

import org.springframework.http.HttpStatus;

public enum ErrorCode {
    INVALID_REQUEST(HttpStatus.BAD_REQUEST, "요청값을 확인해주세요."),
    INVALID_DOCUMENT_UPLOAD(HttpStatus.BAD_REQUEST, "파일 형식, 개수 또는 용량 제한을 확인해주세요."),
    DUPLICATE_DOCUMENT(HttpStatus.CONFLICT, "이 공간에 같은 파일이 이미 있습니다."),
    DOCUMENT_CHANGED(HttpStatus.CONFLICT, "확인하는 동안 파일이 바뀌었습니다. 자료를 다시 열어 확인해주세요."),
    VERSION_FILE_REMOVED(HttpStatus.GONE, "보관 기간이 지나 파일을 정리한 버전입니다."),
    INVALID_DOCUMENT_STATUS(HttpStatus.CONFLICT, "문서 처리 상태를 확인해주세요."),
    // 옮기기 전 공간의 위키에서 자료를 빼지 못한 채로 또 옮기거나 지우면, 남은 내용을 뺄 길이 없어진다.
    DOCUMENT_IN_PROGRESS(HttpStatus.CONFLICT, "AI가 이 자료를 읽는 중입니다. 다 읽은 뒤에 다시 해 주세요."),
    DOCUMENT_ALREADY_IN_JOB(HttpStatus.CONFLICT, "AI 작업을 기다리는 자료입니다. 그 작업이 끝나거나 취소된 뒤에 다시 해 주세요."),
    DOCUMENT_ALREADY_PROCESSED(HttpStatus.CONFLICT, "AI가 이미 다룬 자료입니다. 다시 읽히려면 그 자료의 「다시 시도」를 눌러 주세요."),
    DOCUMENT_REMOVAL_PENDING(HttpStatus.CONFLICT, "옮기기 전 공간의 위키에서 이 자료를 아직 빼지 못했습니다. 먼저 「다시 시도」를 눌러 주세요."),
    DOCUMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "요청한 자료를 찾을 수 없습니다."),
    DOCUMENT_CATEGORY_NOT_FOUND(HttpStatus.NOT_FOUND, "존재하지 않는 문서 카테고리입니다."),
    DOCUMENT_CATEGORY_NAME_DUPLICATED(HttpStatus.CONFLICT, "이미 존재하는 문서 카테고리명입니다."),
    DOCUMENT_CATEGORY_IN_USE(HttpStatus.CONFLICT, "사용 중인 문서 카테고리는 삭제할 수 없습니다."),
    DOCUMENT_CATEGORY_RESERVED(HttpStatus.CONFLICT,
            "「관리자 지시」 카테고리는 AI로 위키를 고칠 때 지시를 남기는 곳이라 이름을 바꾸거나 지울 수 없습니다."),
    INVALID_SCOPE_KEY(HttpStatus.BAD_REQUEST, "scopeKey 형식이 올바르지 않습니다."),
    WIKI_SCOPE_NOT_FOUND(HttpStatus.NOT_FOUND, "존재하지 않거나 접근할 수 없는 Wiki 공간입니다."),
    WIKI_NOT_FOUND(HttpStatus.NOT_FOUND, "Wiki가 없거나 접근할 수 없습니다."),
    WIKI_CAPABILITY_EXPIRED(HttpStatus.NOT_FOUND, "요청한 자료를 찾을 수 없습니다."),
    INVALID_WIKI_FILTER(HttpStatus.BAD_REQUEST, "Wiki 조회 조건이 올바르지 않습니다."),
    EMPTY_CHAT_CONTENT(HttpStatus.BAD_REQUEST, "대화 내용을 입력해주세요."),
    WIKI_EDIT_IN_PROGRESS(HttpStatus.CONFLICT, "이 공간에 올린 자료를 위키로 정리하는 중입니다. 끝난 뒤에 다시 해 주세요."),
    WIKI_EDIT_FAILED(HttpStatus.INTERNAL_SERVER_ERROR, "Wiki 수정에 실패했습니다."),
    AI_JOB_NOT_FOUND(HttpStatus.NOT_FOUND, "AI 작업을 찾을 수 없습니다."),
    INVALID_ACCESS_TOKEN(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다."),
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "인증이 필요합니다."),
    ADMIN_PERMISSION_REQUIRED(HttpStatus.FORBIDDEN, "관리자 권한이 필요합니다."),
    FORBIDDEN(HttpStatus.FORBIDDEN, "접근 권한이 없습니다."),
    NOT_FOUND(HttpStatus.NOT_FOUND, "요청한 리소스를 찾을 수 없습니다."),
    // 수정: 신규 추가. 존재하는 경로에 허용되지 않은 HTTP 메서드로 요청한 경우의 공통 405 코드.
    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "허용되지 않은 요청 메서드입니다."),
    // 수정: 신규 추가. 지원하지 않는 요청 Content-Type(415)에 대한 공통 코드.
    UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "지원하지 않는 Content-Type입니다."),
    // 수정: 신규 추가. 제공할 수 없는 응답 형식(Accept, 406)에 대한 공통 코드.
    NOT_ACCEPTABLE(HttpStatus.NOT_ACCEPTABLE, "요청한 응답 형식을 제공할 수 없습니다."),
    // 수정: 신규 추가. 업로드 파일이 multipart 최대 크기를 초과한 경우의 공통 413 코드.
    PAYLOAD_TOO_LARGE(HttpStatus.PAYLOAD_TOO_LARGE, "업로드 가능한 최대 파일 크기를 초과했습니다."),
    // 수정: 신규 추가. 동시성으로 DB 유니크/FK 제약 위반이 사전 체크를 빠져나간 경우의 공통 409 코드.
    RESOURCE_CONFLICT(HttpStatus.CONFLICT, "요청이 현재 리소스 상태와 충돌합니다."),
    INTERNAL_SERVER_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "서버 내부 오류가 발생했습니다."),

    DEPARTMENT_NOT_FOUND(HttpStatus.BAD_REQUEST, "존재하지 않는 부서입니다."),
    DEPARTMENT_RESOURCE_NOT_FOUND(HttpStatus.NOT_FOUND, "존재하지 않는 부서입니다."),
    DEPARTMENT_NAME_DUPLICATED(HttpStatus.CONFLICT, "이미 존재하는 부서명입니다."),
    DEPARTMENT_IN_USE(HttpStatus.CONFLICT, "사용 중인 부서는 삭제할 수 없습니다."),
    DEFAULT_DEPARTMENT_PROTECTED(HttpStatus.CONFLICT, "기본 부서('미지정')은 이름을 변경하거나 삭제할 수 없습니다."),
    SPACE_NOT_FOUND(HttpStatus.NOT_FOUND, "존재하지 않거나 접근할 수 없는 공간입니다."),
    SPACE_NAME_DUPLICATED(HttpStatus.CONFLICT, "이미 있는 공간 이름입니다."),
    SPACE_PROTECTED(HttpStatus.CONFLICT, "전체 공개 공간은 이름을 바꾸거나 지우거나 구성원을 정할 수 없습니다."),
    SPACE_MEMBER_NOT_ELIGIBLE(HttpStatus.CONFLICT, "가입이 승인된 활성 사용자만 공간에 넣을 수 있습니다."),
    SPACE_MEMBER_NOT_FOUND(HttpStatus.NOT_FOUND, "공간에 없는 사용자입니다."),
    SPACE_ALREADY_JOINED(HttpStatus.CONFLICT, "이미 들어가 있는 공간입니다."),
    SPACE_JOIN_ALREADY_REQUESTED(HttpStatus.CONFLICT, "이미 들어가기를 요청한 공간입니다. 관리자가 답할 때까지 기다려 주세요."),
    // 요청한 사람이 취소했거나, 계정이 막혔거나, 공간이 지워져 요청이 없어진 경우다.
    SPACE_JOIN_REQUEST_NOT_FOUND(HttpStatus.NOT_FOUND, "들어가기 요청을 찾을 수 없습니다. 요청한 사람이 취소했을 수 있습니다."),
    SPACE_JOIN_REQUEST_DECIDED(HttpStatus.CONFLICT, "이미 승인하거나 거절한 요청입니다."),
    SPACE_MANAGER_REQUIRED(HttpStatus.CONFLICT, "승인을 기다리는 자료를 처리할 관리자가 남지 않습니다. 다른 관리자를 먼저 정한 뒤 다시 해 주세요."),
    MEMBER_NOT_FOUND(HttpStatus.NOT_FOUND, "사용자를 찾을 수 없습니다."),
    SIGNUP_REQUEST_NOT_FOUND(HttpStatus.NOT_FOUND, "가입 신청을 찾을 수 없습니다."),
    INVALID_SIGNUP_STATUS(HttpStatus.CONFLICT, "승인 대기 상태의 신청만 처리할 수 있습니다."),
    // 수정(S15P11B106-71): 신규 추가. 가입 승인(APPROVED)되지 않은 계정을 사용자 수정 API로 고치려는 경우의 409
    //   코드(FR-USR-007: 관리자는 "승인된" 사용자 계정만 수정 가능. PENDING/REJECTED는 승인·거부 전용 API로만 상태 변경).
    USER_NOT_MODIFIABLE(HttpStatus.CONFLICT, "승인된 사용자만 수정할 수 있습니다."),
    // 수정(S15P11B106-78): 신규 추가. 관리자가 사용자 수정 API로 자기 자신을 사원으로 강등하거나 비활성화하려는
    //   경우의 409 코드. 본인이 관리자 권한을 잃어 관리자 화면에 접근하지 못하는 운영 사고를 막는다.
    SELF_PRIVILEGE_REMOVAL_FORBIDDEN(HttpStatus.CONFLICT, "자기 자신의 최고관리자 역할을 해제하거나 계정을 비활성화할 수 없습니다."),
    INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "이메일 또는 비밀번호가 올바르지 않습니다."),
    SIGNUP_ALREADY_PENDING(HttpStatus.CONFLICT, "이미 가입 승인 대기 중인 이메일입니다."),
    SIGNUP_ALREADY_APPROVED(HttpStatus.CONFLICT, "이미 가입 완료된 이메일입니다."),
    INVALID_OR_EXPIRED_RESET_TOKEN(HttpStatus.BAD_REQUEST, "비밀번호 재설정 토큰이 올바르지 않거나 만료되었습니다."),
    // 수정: 인증번호 방식 재설정용 코드 신규 추가.
    INVALID_OR_EXPIRED_RESET_CODE(HttpStatus.BAD_REQUEST, "인증번호가 올바르지 않거나 만료되었습니다."),
    // 수정(S15P11B106-98): 로그인 상태 비밀번호 변경 시 현재 비밀번호 불일치(400). 로그인은 되어 있으므로 401이
    //   아니라 요청 검증 실패(400)로 다룬다.
    INVALID_CURRENT_PASSWORD(HttpStatus.BAD_REQUEST, "현재 비밀번호가 올바르지 않습니다."),
    // 수정(S15P11B106-98): 새 비밀번호가 현재 비밀번호와 동일한 경우(400) 거절.
    NEW_PASSWORD_SAME_AS_CURRENT(HttpStatus.BAD_REQUEST, "새 비밀번호는 현재 비밀번호와 다르게 설정해주세요."),
    // 수정: 재설정 요청 rate limit 초과용 429 코드 신규 추가.
    TOO_MANY_REQUESTS(HttpStatus.TOO_MANY_REQUESTS, "요청이 너무 많습니다. 잠시 후 다시 시도해주세요."),
    // 로그인을 여러 번 틀려 잠시 막은 경우의 429. 실제 응답에는 몇 분 뒤에 다시 할 수 있는지 담는다.
    TOO_MANY_LOGIN_ATTEMPTS(HttpStatus.TOO_MANY_REQUESTS, "로그인 시도가 너무 많습니다. 잠시 뒤에 다시 시도해 주세요."),
    CSRF_TOKEN_INVALID(HttpStatus.FORBIDDEN, "CSRF 토큰이 올바르지 않습니다."),
    CSRF_TOKEN_ISSUE_FAILED(HttpStatus.INTERNAL_SERVER_ERROR, "CSRF 토큰을 발급하지 못했습니다."),

    SCHEDULE_NOT_FOUND(HttpStatus.NOT_FOUND, "일정이 없거나 접근할 수 없습니다."),
    INVALID_SCHEDULE(HttpStatus.BAD_REQUEST, "일정 입력값을 확인해주세요."),
    INVALID_SCHEDULE_RANGE(HttpStatus.BAD_REQUEST, "일정 조회 기간이 올바르지 않습니다."),
    INVALID_SCHEDULE_STATUS(HttpStatus.CONFLICT, "일정 상태를 확인해주세요."),
    INVALID_SCHEDULE_SOURCE(HttpStatus.BAD_REQUEST, "일정 원본문서 형식 또는 공개 범위가 올바르지 않습니다."),
    // 수정(S15P11B106-87): 낙관적 동시성 충돌. 다른 사용자가 먼저 수정해 요청의 expectedUpdatedAt이 현재 값과
    //   다른 경우의 409. 나중 저장이 오래된 화면 데이터로 덮어쓰는 것을 막는다.
    SCHEDULE_VERSION_CONFLICT(HttpStatus.CONFLICT, "다른 사용자가 먼저 수정한 일정입니다. 새로고침 후 다시 시도해주세요."),

    INVALID_INQUIRY(HttpStatus.BAD_REQUEST, "문의 입력값 또는 이미지 파일을 확인해주세요."),
    INVALID_INQUIRY_FILTER(HttpStatus.BAD_REQUEST, "문의 조회 조건이 올바르지 않습니다."),
    INQUIRY_NOT_FOUND(HttpStatus.NOT_FOUND, "문의가 없거나 조회할 수 없습니다."),
    INQUIRY_ASSIGNEE_NOT_ELIGIBLE(HttpStatus.CONFLICT, "선택한 회원은 문의 담당자로 지정할 수 없습니다."),
    // 수정(S15P11B106-71): 신규 추가. 미처리(PENDING) 문의 담당자를 사원 강등·비활성화하려는 경우의 409 코드
    //   (DR-027: 미처리 문의가 남은 담당자의 비활성화 또는 사원 전환은 충돌로 거부). 문의가 담당자 없이 붕 뜨는 것을 막는다.
    INQUIRY_ASSIGNEE_HAS_PENDING(HttpStatus.CONFLICT, "답하지 않은 문의를 맡은 사람입니다. 문의를 다른 담당자에게 넘긴 뒤 다시 해 주세요."),
    INQUIRY_FORBIDDEN(HttpStatus.FORBIDDEN, "문의에 대한 권한이 없습니다."),
    // 쓴 사람은 답을 받기 전까지만 담당자를 바꾼다. 답을 받은 뒤에는 새로 묻는다.
    INQUIRY_ALREADY_ANSWERED(HttpStatus.CONFLICT, "답변을 받은 문의는 담당자를 바꿀 수 없습니다. 더 물을 것은 새 문의로 보내 주세요."),
    INQUIRY_ANSWER_NOT_FOUND(HttpStatus.NOT_FOUND, "문의 답변이 존재하지 않습니다."),
    // 수정(S15P11B106-105): 신규 추가. 두 담당자가 거의 동시에 같은 문의에 답변을 등록해 inquiry_id UNIQUE 제약에
    //   걸린 경우의 409 코드. 서버 오류가 아니라 "이미 답변이 등록됨" 업무 충돌이다.
    INQUIRY_ANSWER_ALREADY_EXISTS(HttpStatus.CONFLICT, "이미 답변이 등록된 문의입니다."),

    // 수정: 신규 추가. 질문 이력 조회의 필터·페이지값 오류(400).
    INVALID_QUESTION_FILTER(HttpStatus.BAD_REQUEST, "질문 이력 조회 조건이 올바르지 않습니다."),
    // 추가(S15P11B106-169): AI 에이전트용 일정 조회는 questionId로 권한을 판정하므로, 그 번호가 없으면
    //   판정 근거가 없다. 계약(내부 API)이 정한 404 코드다.
    QUESTION_NOT_FOUND(HttpStatus.NOT_FOUND, "요청한 질문을 찾을 수 없습니다."),

    // 챗봇 답변 생성 중 AI 서버를 쓸 수 없는 경우(계약의 503).
    AI_SERVER_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "AI 답변 서버를 이용할 수 없습니다.");

    private final HttpStatus status;
    private final String message;

    ErrorCode(HttpStatus status, String message) {
        this.status = status;
        this.message = message;
    }

    public HttpStatus status() {
        return status;
    }

    public String message() {
        return message;
    }
}
