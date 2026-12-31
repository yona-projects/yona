---
title: Helm 차트 설계
type: plan
updated: 2026-12-29
sources:
  - deploy/helm/test-chart.sh
  - architecture/container-image-plan.md
  - architecture/fresh-install-guide.md
---

# Helm 차트 설계

> **상태: 구현 완료(2026-11-20).** 구현은 `deploy/helm/yona/`이고 시험 결과와 못 한 것은 이 문서 끝에 있다. 아래 1~5절은 설계 당시의 계획이고, 구현하면서 달라진 곳은 표와 목록에 함께 적었다. 기본 설치 방법은 [설치 스크립트](https://github.com/yona-projects/yona-install)이고, 이 문서는 쿠버네티스에 올리려는 사이트를 위한 **별도 방법**이다. 이미지는 [container-image-plan.md](container-image-plan.md)에 의존한다.

## 1. 목적과 범위

- Yona v2를 쿠버네티스에 올리는 Helm 차트를 제공한다.
- **서버를 한 개만** 띄우는 것을 전제로 한다. 데이터 디렉터리에 저장소, 첨부, 비밀 키, SSH 호스트 키가 있고, 내장 검색(X-60)이 단일 노드 전용이기 때문이다.
- DB는 **PostgreSQL을 함께 띄우는 것이 기본**이고, `database.url`을 적으면 외부 DB를 쓴다(D-154, 6절). 처음 설계는 외부 DB만 지원했다.
- 신규 설치만 다룬다. v1.6 이관은 설치 스크립트의 이관 모드로 한다.

## 2. 차트 구성 제안

| 리소스 | 내용 |
|---|---|
| 워크로드 | **StatefulSet, 복제본 1개 고정**(또는 `Deployment`에 `strategy: Recreate`와 단일 읽기 쓰기 볼륨). 두 개가 같은 데이터 볼륨에 동시에 쓰면 안 된다 |
| 볼륨 | `PersistentVolumeClaim`을 `yona.data-dir`에 붙인다. 크기와 `storageClass`는 값으로 받는다. **지우지 않는다**(StatefulSet의 `volumeClaimTemplates`로 만들어 `helm uninstall`로 지워지지 않는다) |
| 서비스 | 웹(8080), 선택으로 내장 SSH(2222). SSH는 `LoadBalancer`나 `NodePort`로 열 수 있게 값으로 받는다 |
| 인그레스 | 선택. HTTPS 뒤 운영이면 `yona.scheme=https`와 `server.forward-headers-strategy=framework`를 함께 준다([fresh-install-guide.md](fresh-install-guide.md) 5절) |
| 설정 | 비밀이 아닌 것은 StatefulSet의 환경 변수로 넣고(`ConfigMap`은 만들지 않았다), 나머지 설정은 `yona.extraEnv`로 더한다. `Secret`에는 DB 비밀번호만 두며 `database.existingSecret`도 받는다 |
| 프로브 | 시작 프로브는 `/-_-actuator/health`, liveness는 `/-_-actuator/health/liveness`, readiness는 `/-_-actuator/health/readiness`(DB와 데이터 디렉터리만 본다) |
| 자원 | 요청과 한도를 값으로 받는다. JVM 힙은 컨테이너 한도 비율로 정한다([컨테이너 이미지](container-image-plan.md)) |
| 보안 | 비루트, 읽기 전용 루트 파일 시스템(쓰는 곳은 데이터 볼륨과 임시 폴더만), 권한 상승 금지 |

## 3. 값(`values.yaml`) 제안

- `image.repository`, `image.tag`(기본은 차트의 `appVersion`)
- `database.type`(`postgresql` 권장 기본, `mariadb`, `h2`, `mssql`, `cubrid`), `database.url`, `database.username`, `database.existingSecret`
- `yona.scheme`, `yona.hostname`, `yona.behindHttpsProxy`, `yona.timezone`, `yona.extraEnv`(데이터 디렉터리는 `/data`로 고정이다)
- `ssh.enabled`, `ssh.port`, `ssh.publicPort` (**시스템 sshd 연동은 없다**)
- `persistence.size`, `persistence.storageClass`, `persistence.existingClaim`
- `ingress.*`, `resources`, `nodeSelector`, `tolerations`

H2는 개발과 시험용으로만 안내하고 운영 값으로 쓰지 않도록 차트 설명에 적는다.

## 4. 구현 전에 확인할 것 (설계 당시 목록)

1. 컨테이너 이미지가 먼저 있어야 한다.
2. ~~복제본 1개와 업데이트 때의 끊김~~ **결정됨(2026-11-20 선생님)**: 복제본 1개로 고정하고, **업데이트 때 서비스가 잠깐 끊기는 것을 받아들인다.** 기존 파드를 내린 뒤 새 파드를 올리므로 시작(스키마 갱신 포함)하는 동안 수 초에서 수 분 끊긴다. 대신 데이터 디렉터리에 두 서버가 동시에 쓰는 일과, 스키마 갱신이 두 버전 사이에서 부딪치는 일을 원천적으로 막는다.
3. 환영 화면에서 관리자를 만든 뒤 **서버를 다시 시작**해야 한다. 쿠버네티스에서는 파드 재시작이 되므로 안내 문구와 방법(예: `kubectl rollout restart`)을 적는다. `yona.secret`을 미리 주면 환영 화면이 나오지 않고 관리자의 초기 비밀번호를 `yona.initial-admin-password`나 첫 기동 로그로 알아내야 하므로(A-651) 신규 설치에서는 주지 않는다([fresh-install-guide.md](fresh-install-guide.md) 4절).
4. ~~읽기 전용 루트 파일 시스템의 쓰는 경로~~ **확인함(2026-11-20)**: 쓰는 곳은 데이터 볼륨과 `/tmp`뿐이다(Tomcat의 `tomcat-docbase.*`, `tomcat.*`). `/tmp`에 `emptyDir`를 붙인다. **비루트일 때 볼륨 소유권이 맞지 않으면 시작할 때 로그 파일을 만들지 못하므로 `fsGroup`(또는 `runAsUser`와 소유권)을 반드시 맞춘다.** 자세한 결과는 [container-image-plan.md](container-image-plan.md) 4절.
5. ~~차트 게시 방식~~ **결정됨(2026-11-20 선생님)**: **OCI 레지스트리**(이미지와 같은 GitHub Container Registry)에 올린다(`helm install oci://...`, Helm 3.8 이상). 정적 `index.yaml` 저장소는 두지 않는다. 서명은 이미지와 같이 처음에는 하지 않는다.
6. 폐쇄 환경에서 이미지와 차트를 내부 레지스트리로 옮기는 방법을 안내한다.

## 5. 시험 기준 (구현 때)

- `helm lint`와 `helm template`이 오류 없이 끝난다(값 조합별).
- 로컬 클러스터(kind 등)에 외부 PostgreSQL로 설치하고 readiness가 통과한다.
- 파드를 지워도(볼륨 유지) 데이터, 비밀 키, SSH 호스트 키가 그대로다.
- `helm uninstall` 뒤에도 볼륨이 남는다.
- `helm upgrade`로 새 이미지 태그를 올렸을 때 스키마가 시작 때 맞춰진다.

## 6. 함께 띄우는 PostgreSQL (D-154, 차트 0.2.0)

| 항목 | 내용 |
|---|---|
| 만드는 조건 | `database.type`이 `postgresql`이고 `database.url`이 비어 있고 `postgresql.enabled`가 `true`(기본)일 때. 예전 차트는 주소가 없으면 설치되지 않았으므로 기존 설치에는 새로 생기지 않는다 |
| 리소스 | `<배포 이름>-postgresql` StatefulSet(복제본 1개, `postgres:16`)과 ClusterIP 서비스, 별도 볼륨(기본 10Gi) |
| 비밀번호 | `existingSecret`이나 `password`를 주지 않으면 32자 무작위 값을 만들어 `<배포 이름>-db` Secret에 둔다. 업그레이드 때는 이미 있는 값을 읽어 그대로 쓴다 |
| 제거 | `helm uninstall`을 해도 볼륨과 Secret이 남는다. 같은 이름으로 다시 설치하면 이어서 쓴다 |
| 시작 순서 | Yona 파드의 초기화 컨테이너가 `pg_isready`로 기다린다 |
| 보안 | 비루트(999), 읽기 전용 루트, 모든 capability 제거, 비밀번호는 파일로 전달 |

주의할 점은 다음과 같다.

- `helm template`으로 배포하는 도구(Argo CD 등)는 기존 Secret을 읽지 못해 매번 새 비밀번호를 만든다. 이때는 `existingSecret`을 준다.
- 비밀번호는 볼륨이 빈 첫 시작에만 적용된다. 나중에 바꾸려면 데이터베이스에서 `ALTER ROLE`을 먼저 실행하고 Secret을 맞춘다.
- 이미지의 주 버전을 올리면 기존 볼륨을 읽지 못한다. 덤프한 뒤 새 볼륨에 복원한다.
- 외부 데이터베이스인데 비밀번호도 `database.existingSecret`도 없으면 설치와 업그레이드가 오류로 멈춘다. 차트가 쓰는 이름(`<전체 이름>-db`)으로 Secret을 직접 만들어 두었으면 클러스터에서 찾아 받아들인다. 클러스터에 접속하지 않는 렌더링(`helm template`, Argo CD)은 찾을 수 없으므로 `database.existingSecret`에 그 이름을 준다.
- 배포 이름이 길면 StatefulSet의 이름을 52자로 줄인다(파드 이름과 레이블의 한도). 이미 설치한 StatefulSet은 `lookup`으로 찾아 이름을 유지한다.
- 자동 백업과 이중화는 없다. 필요하면 외부 DB나 PostgreSQL 오퍼레이터를 쓴다.
- `helm upgrade --reuse-values`로 올린 예전 설치에는 `postgresql` 값이 없으므로 템플릿이 없는 경우를 받아들인다.

## 시험 결과

| 날짜 | 시험 | 결과 |
|---|---|---|
| 2026-11-20 | `helm lint`, 값 조합별 `helm template`, 렌더링 규칙(`deploy/helm/test-chart.sh`), `kubectl --dry-run=client` | 통과 |
| 2026-12-24 | minikube(쿠버네티스 1.37)에 PostgreSQL과 ingress-nginx를 두고 배포 이름 `yona`로 설치 | HTTPS 인그레스로 관리자 설정, 재시작, 로그인, 프로젝트 만들기, 20MB `git push`, 내장 SSH(NodePort) 복제 통과 |
| 2026-12-25 | minikube에 차트 0.2.0을 기본값으로 설치(함께 띄우는 PostgreSQL). 업그레이드, PostgreSQL 파드 삭제, 제거 뒤 재설치, `existingSecret`, 차트 0.1.1(외부 DB)에서 `--reuse-values`로 업그레이드 | 45초 만에 준비 완료, 테이블 90개. 업그레이드와 재설치 뒤에도 비밀번호와 데이터가 그대로이고, 예전 설치의 Yona 파드는 다시 시작하지 않았다. `pg_dump` 백업 명령 통과 |

차트를 OCI 레지스트리에 게시하는 일은 하지 않았다.
