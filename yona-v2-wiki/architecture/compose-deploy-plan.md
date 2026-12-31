---
title: docker-compose 배포 설계
type: plan
updated: 2026-12-29
sources:
  - deploy/compose/test-compose.sh
  - architecture/container-image-plan.md
  - architecture/fresh-install-guide.md
---

# docker-compose 배포 설계

> **상태: 구현 완료(2026-11-20).** 구현은 `deploy/compose/`이고 시험 결과와 못 한 것은 이 문서 끝에 있다. 아래는 설계 당시의 계획이다. 기본 설치 방법은 [설치 스크립트](https://github.com/yona-projects/yona-install)이고, 이 문서는 컨테이너로 한 번에 띄우려는 사이트를 위한 **별도 방법**이다. 이미지는 [container-image-plan.md](container-image-plan.md)에 의존한다.

## 1. 목적과 범위

- Yona 서버와 DB를 `docker compose`(또는 `podman compose`) 한 번으로 띄우는 **운영용** 파일 묶음을 제공한다.
- 저장소 루트의 `docker-compose.yml`은 **개발용**(PostgreSQL 25432 포트와 mailpit)이라 그대로 두고, 운영용은 `deploy/compose/`에 둔다.
- 신규 설치만 다룬다. v1.6 이관은 설치 스크립트의 이관 모드로 한다.

## 2. 구성 제안

| 서비스 | 내용 |
|---|---|
| `yona` | 컨테이너 이미지. `/data` 볼륨, 8080(웹), 선택으로 2222(내장 SSH). `restart: unless-stopped` |
| `db` | **`postgres`는 기본으로 시작한다**(D-154). `YONA_POSTGRES_REPLICAS=0`이면 시작하지 않는다. `mariadb`(12.3.3)는 프로파일로 고른다. H2 파일 DB와 외부 DB는 DB 서비스 없이 `yona`만 쓴다 |
| `mailpit`(선택) | 메일 확인용. 운영에서는 쓰지 않고 SMTP 서버를 가리킨다. 만든 파일에는 넣지 않았다 |

DB 종류 선택은 설치 스크립트의 선택(PostgreSQL 권장, MariaDB, Cubrid, SQL Server, H2)과 같은 기준을 따르되, **compose에서 지원하는 것은 PostgreSQL, MariaDB, H2로 시작**하고 Cubrid와 SQL Server는 외부 DB 접속 정보 입력으로 안내한다(공식 이미지와 설정이 따로 필요해서. 필요하면 후속으로 넣는다).

## 3. 설계 규칙

- `yona`는 `depends_on`에 DB의 `condition: service_healthy`를 걸어 DB가 준비된 뒤에 시작한다. DB 서비스에는 상태 확인(PostgreSQL은 `pg_isready`, MariaDB는 공식 이미지의 상태 확인 스크립트)을 둔다.
- 비밀번호는 `.env`에 쓰지 않고 compose의 `secrets`(`secrets/` 아래의 파일)로 주며, Yona는 이를 스프링의 configtree로 읽는다. `yona.secret`은 환영 화면이 정해 `/data`에 저장한다. 샘플은 `env/postgres.env`, `env/mariadb.env`, `env/h2.env`로 제공하고 **기본 비밀번호를 고정하지 않는다**(설치 스크립트와 같은 원칙).
- 데이터는 이름 있는 볼륨으로 둔다. 정리할 때는 `docker compose down -v`가 데이터를 지운다고 문서에 분명히 적는다.
- DB 데이터베이스는 MariaDB는 `utf8mb4`와 `utf8mb4_bin`으로 만든다(공식 이미지의 환경 변수와 서버 옵션으로 지정하며, 서버 설정 파일은 덮어쓰지 않는다).
- 부팅 때 자동 시작: `restart: unless-stopped`와 호스트의 `docker.service` `enable`이 짝이다. Podman은 Quadlet이나 systemd 단위로 감싸야 한다(설치 스크립트의 "부팅 때 자동 시작"과 같은 확인이 필요하다).
- 폐쇄 환경: 이미지를 `save`와 `load`로 옮기고 `pull_policy: never`를 쓰는 변형을 안내한다(만든 파일에는 이 설정이 없다).
- 시스템 sshd 연동은 컨테이너에서 쓰지 않으므로 SSH는 내장 서버(MINA)만 켠다. 포트는 호스트의 22를 내장 서버로 보내는 포트 전달(`yona.ssh.public-port` 설정)을 안내한다. SSH는 덧붙임 파일 `docker-compose.ssh.yml`로 켠다.

## 4. 구현 전에 확인할 것 (설계 당시 목록)

1. 컨테이너 이미지가 먼저 있어야 한다. 이 문서의 시험은 모두 그 이미지에 의존한다.
2. `podman compose`로도 같은 파일이 그대로 도는지(프로파일, `depends_on` 조건 지원 여부). `docker compose`는 2026-12-24에 확인했다. Podman은 이 컴퓨터에 없어 확인하지 못했다. 읽기 전용 루트로 돌릴 때는 `/tmp`를 쓰기 가능하게 두고, 데이터 볼륨의 소유권은 이미지가 맞춘다([container-image-plan.md](container-image-plan.md) 4절).
3. MariaDB 12.3.3 공식 이미지의 문자 집합과 정렬 규칙 지정 방법(환경 변수와 명령 인자). 시험에서 서버 기본 정렬 규칙이 `utf8mb4_uca1400_ai_ci`였고, 데이터베이스를 `utf8mb4_bin`으로 만들면 통과했다([설치 스크립트의 MariaDB 12.3.3 확인 기록](https://github.com/yona-projects/yona-install/blob/master/docs/design.md)).
4. 첫 시작(스키마 생성)이 길 때 `yona`의 상태 확인 유예 시간.
5. 환영 화면에서 관리자 계정을 만든 뒤 **서버를 다시 시작**해야 한다([fresh-install-guide.md](fresh-install-guide.md)). 컨테이너 재시작으로 처리되는지와 안내 문구.

## 5. 시험 기준 (구현 때)

- 세 구성(PostgreSQL, MariaDB, H2)에서 `docker compose up -d` 한 번으로 상태 확인이 통과한다.
- `docker compose down` 뒤 다시 `up`을 해도(볼륨 유지) 데이터가 그대로다.
- 호스트를 재부팅한 뒤에도 자동으로 올라온다.
- 같은 파일이 `podman compose`에서도 도는지 한 번 확인한다.

## 6. PostgreSQL을 기본으로 시작하기 (D-154)

- `.env`에 `YONA_VERSION`만 있으면 Yona와 PostgreSQL이 함께 시작한다. `YONA_DB_URL`의 기본값이 함께 띄우는 PostgreSQL이다.
- `postgres` 서비스는 프로파일 대신 실행 개수(`YONA_POSTGRES_REPLICAS`, 기본 1)로 끈다. 프로파일은 "지정하지 않으면 시작"을 표현하지 못한다. `yona`의 `depends_on`이 `required: false`라 0개여도 Yona가 시작한다.
- 예전 `env/mariadb.env`와 `env/h2.env`로 만든 `.env`에는 이 값이 없다. 배포 파일을 새로 받은 뒤 그대로 쓰면 쓰지 않는 PostgreSQL이 하나 더 시작하므로 `YONA_POSTGRES_REPLICAS=0`을 더한다. Yona가 연결하는 데이터베이스는 바뀌지 않는다. PostgreSQL을 쓰던 `.env`는 고칠 것이 없다.

## 시험 결과

| 날짜 | 시험 | 결과 |
|---|---|---|
| 2026-11-20 | 구조 검증(`deploy/compose/test-compose.sh`)과 같은 구성의 `docker run`(`test-compose-equivalent.sh`): PostgreSQL 16과 MariaDB 12.3.3에서 스키마 생성, 비밀번호 파일 읽기(틀린 값이면 시작 실패), 환경 변수로 내장 SSH 켜기 | 통과 |
| 2026-12-24 | 릴리스 jar로 만든 이미지로 PostgreSQL, MariaDB, H2 구성을 각각 `docker compose up -d` | 세 구성 모두 healthy, 환영 화면 확인 |
| 2026-12-24 | `ghcr.io` 이미지로 PostgreSQL 구성 | healthy, 첫 화면 확인 |
| 2026-12-25 | PostgreSQL을 기본으로 바꾼 뒤 `ghcr.io` 이미지로 `env/`의 세 구성을 각각 `docker compose up -d` | 세 구성 모두 `UP`, 첫 화면 200. PostgreSQL은 기본 구성에서만 시작했고, `down` 뒤 다시 `up`을 해도 정상 |

`podman compose` 호환은 도구가 없어 확인하지 못했다.
