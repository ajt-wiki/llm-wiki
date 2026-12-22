# backend — Spring Boot API 서버

Java 21, Spring Boot 4, Gradle, PostgreSQL 17 + `pg_bigm`(한국어 2글자 단위 검색). 패키지 루트는 `com.ajt`다.

```bash
./gradlew test       # 시험
./gradlew build      # 빌드와 시험
./gradlew bootRun    # 로컬 실행
```

- 구현 규칙(의존성 주입, JSON, 테이블 사이의 연결)은 `../docs/conventions/backend-spring-convention.md`에 있다.
- `concurrency/` 시험은 실제 PostgreSQL을 Testcontainers로 띄운다. Docker가 없으면 실패하지 않고 건너뛰므로, 돌렸다고 말하기 전에 건너뛴 시험이 없는지 확인한다: `node ../scripts/check-no-skipped-tests.mjs build/test-results/test`
- `/internal/**` 컨트롤러는 AI 서버가 부르고, `global/ai/`는 AI 서버를 부른다. 고칠 때 `../ai/`의 짝도 함께 확인한다.
