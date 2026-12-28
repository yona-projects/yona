# 컨테이너 배포

Yona v2를 컨테이너와 쿠버네티스에 배포하는 파일입니다. 서버에 직접 설치하는 프로그램은 [yona-install](https://github.com/yona-projects/yona-install) 저장소에 있습니다.

이미지는 `ghcr.io/yona-projects/yona:<버전>`(amd64, arm64)입니다. `latest` 태그는 없습니다.

| 방식 | 위치 | 설계와 시험 |
|---|---|---|
| Dockerfile(비루트, `/data` 볼륨, 읽기 전용 루트 가능) | [docker](docker/Dockerfile) | [container-image-plan.md](../yona-v2-wiki/architecture/container-image-plan.md) |
| docker compose(PostgreSQL을 함께 시작하는 것이 기본. MariaDB, H2, 외부 DB 선택 가능) | [compose](compose/docker-compose.yml) | [compose-deploy-plan.md](../yona-v2-wiki/architecture/compose-deploy-plan.md) |
| Helm 차트(복제본 1개 StatefulSet. PostgreSQL을 함께 시작하는 것이 기본. 외부 DB 선택 가능) | [helm/yona](helm/yona) | [helm-chart-plan.md](../yona-v2-wiki/architecture/helm-chart-plan.md) |

설치 순서는 위키의 [Yona 2.0 설치하기](https://github.com/yona-projects/yona/wiki/Yona-2.0-%EC%84%A4%EC%B9%98%ED%95%98%EA%B8%B0) 3절과 4절에 있습니다. 저장소 최상위의 `docker-compose.yml`은 개발용입니다.

## 배포 이름이 긴 Helm 설치

StatefulSet의 이름이 52자를 넘으면 쿠버네티스가 파드를 만들지 못합니다. 새로 설치하면 차트가 이름을 줄이지만, 옛 차트로 만든 StatefulSet이 있으면 데이터를 잃지 않도록 그 이름을 그대로 씁니다. 이 이름으로 멈춘 설치는 업그레이드로 고쳐지지 않으므로 지우고 다시 설치합니다.

다시 설치해도 되는지는 **데이터베이스가 한 번이라도 실행되었는지**로 판단합니다. 함께 설치한 PostgreSQL을 쓰면 PostgreSQL 파드를, 외부 데이터베이스를 쓰면 Yona 파드를 봅니다.

- 그 파드가 한 번도 만들어지지 않았으면 다시 설치합니다. PostgreSQL의 이름이 더 길어 PostgreSQL만 만들어지지 않고 Yona 파드는 `Init` 상태로 기다리는 경우가 많은데, 이때도 다시 설치합니다. 볼륨 요청(PVC)이 보여도 안은 비어 있습니다.
- 그 파드가 한 번이라도 실행되었으면 데이터가 볼륨에 있으므로 이 방법을 쓰지 않습니다.

```bash
kubectl get statefulset,pod,pvc -n <네임스페이스> -l app.kubernetes.io/instance=<배포 이름>   # 파드가 없는 StatefulSet이 어느 것인지 확인
helm uninstall <배포 이름> -n <네임스페이스>
helm install <배포 이름> deploy/helm/yona -n <네임스페이스> -f <값 파일>
```

## 이미지 직접 만들기

jar가 있는 폴더를 빌드 컨텍스트로 줍니다. 저장소 최상위에서 실행합니다.

```bash
docker build -f deploy/docker/Dockerfile --build-arg JAR=yona-2.0.0-rc3.jar -t yona:2.0.0-rc3 <jar가 있는 폴더>
```

## 릴리스 jar 만들기

릴리스 태그가 붙은 커밋에서 빌드하면 jar의 이름과 기록되는 버전이 태그와 같아집니다. 태그를 붙이기 전에 만들려면 버전을 직접 지정합니다.

```bash
./gradlew bootJar -PreleaseVersion=<버전>    # build/libs/yona-<버전>.jar
unzip -p build/libs/yona-<버전>.jar META-INF/build-info.properties | grep build.version
```

버전을 정하지 않은 개발 빌드는 `2.0.0-SNAPSHOT`입니다. 이 파일을 릴리스로 올리면 관리자 화면이 같은 버전을 새 버전으로 알립니다.

## 시험

```bash
deploy/docker/test-image.sh <이미지>               # 비루트, 읽기 전용 루트, 상태 확인, 정상 종료, 데이터 유지
deploy/compose/test-compose.sh                     # compose 파일의 구조
deploy/compose/test-compose-equivalent.sh <이미지>  # PostgreSQL과 MariaDB로 실제 시작
deploy/helm/test-chart.sh                          # 차트 렌더링
```
