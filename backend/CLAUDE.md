# backend — Spring Boot API 서버

공통 규칙(Git·REST API 컨벤션, 요구사항, ERD)은 루트 `../docs/`가 기준이다. 루트 `CLAUDE.md` 참조.

## 스택

- Java + Spring Boot, Gradle 빌드
- PostgreSQL 17 + `pg_bigm` (한국어 2-gram 전문검색). `../docs/db/erd.sql` 기준
- 패키지 루트: `com.ajt`

## 명령

```bash
./gradlew build      # 빌드 + 테스트
./gradlew test       # 테스트만
./gradlew bootRun    # 로컬 실행
```

`concurrency/` 시험은 Testcontainers PostgreSQL 이라 Docker 가 없으면 말없이 건너뛴다. CI 는 건너뛴 시험이 있으면 실패한다 (`../scripts/check-no-skipped-tests.mjs`).

## 규칙

- API는 `../docs/conventions/rest-api-convention.md`와 `../docs/api/` 계약을 따른다. 계약에 없는 API를 임의로 만들지 않는다.
- 스프링 구현(생성자 주입, JSON 직렬화, 테이블 사이의 연결)은 `../docs/conventions/backend-spring-convention.md`를 따른다.
- **DB 스키마(`../docs/db/erd.sql`)와 엔티티 매핑(`@Table`/`@Column`의 name·타입·제약)은 루트 `CLAUDE.md`의 「DB 스키마 변경 원칙」을 지키면 합의 없이 바꿀 수 있다.** 바꾸려던 것이 아닌데 코드와 ERD가 어긋나면 ERD를 정답으로 보고 엔티티를 ERD에 맞춘다.
- 테이블 사이의 연결은 조인 테이블과 FK로 만든다. 자세한 기준은 `backend-spring-convention.md` §3을 따른다.
- 설계 이력: `docs/superpowers/plans/`, `docs/superpowers/specs/` (백엔드 전용 설계 문서)
