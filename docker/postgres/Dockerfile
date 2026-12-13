# pg_bigm 이 들어간 PostgreSQL. `docs/db/erd.sql` 첫머리의 `CREATE EXTENSION pg_bigm` 이
# 이 이미지에 의존한다.
#
# pg_bigm 은 PGDG apt 에 패키지가 없다 (RPM 만 배포된다). 소스로 빌드한다.
ARG PG_MAJOR=17
ARG PG_BIGM_VERSION=1.2-20250903

FROM postgres:${PG_MAJOR} AS build
ARG PG_MAJOR
ARG PG_BIGM_VERSION
RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        build-essential curl ca-certificates libicu-dev postgresql-server-dev-${PG_MAJOR} \
    && curl -fsSL "https://github.com/pgbigm/pg_bigm/archive/refs/tags/v${PG_BIGM_VERSION}.tar.gz" \
        | tar -xz -C /tmp \
    && make -C "/tmp/pg_bigm-${PG_BIGM_VERSION}" USE_PGXS=1 \
    && make -C "/tmp/pg_bigm-${PG_BIGM_VERSION}" USE_PGXS=1 install

FROM postgres:${PG_MAJOR}
ARG PG_MAJOR
COPY --from=build /usr/lib/postgresql/${PG_MAJOR}/lib/pg_bigm.so /usr/lib/postgresql/${PG_MAJOR}/lib/
COPY --from=build /usr/share/postgresql/${PG_MAJOR}/extension/pg_bigm* /usr/share/postgresql/${PG_MAJOR}/extension/
