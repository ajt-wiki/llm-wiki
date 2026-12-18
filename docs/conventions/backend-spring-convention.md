# 백엔드 Spring 구현 규칙

Spring Boot 백엔드(`backend/`)의 구현 규칙을 정의합니다.
공통 API 규칙은 [rest-api-convention.md](rest-api-convention.md), 스키마는 [../db/erd.sql](../db/erd.sql)을 따릅니다.

---

## 1. 의존성 주입

- 스프링 빈의 의존성은 **생성자 주입**으로만 받는다.
- 필드 주입(`@Autowired` 필드)과 세터 주입을 사용하지 않는다.
- 주입 대상 필드는 `private final`로 선언한다.
- 생성자가 하나면 `@Autowired`를 생략한다.

```java
@Service
public class ScheduleService {

    private final ScheduleRepository scheduleRepository;
    private final CurrentMemberProvider currentMemberProvider;

    public ScheduleService(
            ScheduleRepository scheduleRepository,
            CurrentMemberProvider currentMemberProvider
    ) {
        this.scheduleRepository = scheduleRepository;
        this.currentMemberProvider = currentMemberProvider;
    }
}
```

이유: 불변(final) 보장, 테스트 시 목(mock) 주입 용이, 순환 참조 조기 발견.

---

## 2. JSON 직렬화

- JSON 직렬화·역직렬화는 `com.fasterxml.jackson`을 표준으로 사용한다.
- 응답·요청 JSON 필드명은 `camelCase`로 직렬화한다.
- enum과 상태값은 소문자 `snake_case`로 직렬화한다 (예: `DRAFT` → `"draft"`).
- 엔티티를 요청·응답 객체로 직접 노출하지 않고 요청 DTO·응답 DTO를 사용한다.
- PATCH 요청의 "필드 생략 vs 명시적 `null`" 구분([rest-api-convention.md](rest-api-convention.md) §4.2)은 Jackson 기반으로 처리한다.

---

## 3. 테이블 사이의 연결

다른 테이블의 행을 가리키는 목록은 **조인 테이블과 FK**로 저장한다. 같은 연결은 한 곳에만 저장한다.

JSON 컬럼에는 FK를 걸 수 없어, 가리키던 행이 지워져도 DB가 막거나 정리하지 못한다.
양쪽 테이블에 나눠 저장하면 두 목록이 서로 어긋날 수도 있다.

- 예시: `schedule_space` (일정을 공개한 공간), `space_member` (공간 구성원). 공간 삭제를 `ON DELETE RESTRICT`로 막고, 지울 때는 애플리케이션이 순서대로 지운다.
- 부모 행을 지우는 동안 자식이 새로 들어오지 못하게 하려면 네이티브 `FOR UPDATE`로 잠근다. JPA의 `PESSIMISTIC_WRITE`는 PostgreSQL에서 `FOR NO KEY UPDATE`라 FK 검사를 막지 못한다(`SpaceDeletionLock`).
- 같은 연결이 두 번 들어가지 않도록 두 FK를 묶어 `UNIQUE`를 건다.
- 삭제할 때의 동작(`RESTRICT`, `CASCADE`)은 관계마다 정하고, 이유를 변경 SQL 파일에 적는다.
- 조인 테이블을 쓰면 지연 로딩 N+1이 생기므로 컬렉션에 `@BatchSize`를 지정한다.
- FK 위반은 500으로 나가므로, 계약이 요구하는 오류 코드가 있으면 삭제 전에 애플리케이션에서도 확인한다.

### 예외: 다른 행을 가리키지 않는 값

작업 결과나 첨부파일 정보처럼 그 행에만 속한 값의 묶음은 JSON 컬럼으로 저장한다.

- 예시: `ai_job.document_results`, `inquiry.attachment_refs`.
- Hibernate `@JdbcTypeCode(SqlTypes.JSON)`을 사용하고, DB 컬럼은 `JSONB`로 정의한다.

### 아직 JSON으로 남아 있는 연결

`wiki.document_refs`, `document.document_wiki_refs`, `wiki.wiki_refs`, `wiki_scope.department_refs`, `ai_job.document_ids`는 예전 규칙에 따라 JSON으로 저장되어 있다.
한꺼번에 바꾸지 않고, 고칠 일이 생긴 연결부터 하나씩 옮긴다.
