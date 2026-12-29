#!/usr/bin/env bash
# v1.6 데이터베이스를 이어받을 때 필요한 설정 변환과 데이터 보정을 한 번에 돌린다.
#   설정) v1.6 conf/application.conf를 v2 속성 파일로 변환(--v16-conf를 줄 때)
#   데이터) 0) 범위 문자열 이관  1) 풀 리퀘스트 번호 정리  2) 옛 사용자 토큰 이관  3) 리뷰어 설정 이관  4) 승인 리뷰 채우기  5) LDAP 설정 이관
#   저장소) 데이터 이관이 끝나면 Git 저장소의 풀 리퀘스트 숨은 참조 이름을 refs/yobi/...에서 refs/yona/...로 옮긴다(tools/migrate-git-refs.sh, D-93).
#           옮길 곳은 --yona.data-dir(또는 --yona.data, 환경 변수 YONA_DATA_DIR)의 repo/git이다. 저장소를 먼저 그 폴더에 복사해 둔다.
# 데이터 이관은 반드시 서버를 끈 상태에서 실행한다. 몇 번을 돌려도 결과가 같다. 서버와 같은 설정(DB 접속, yona.data-dir)을 써야 한다.
#
# 사용법: scripts/migrate-v16.sh <yona.jar 경로> [--v16-conf=<application.conf>] [--v16-conf-out=<출력 속성 파일>]
#                                [--v16-conf-force] [--v16-conf-only] [서버를 시작할 때 쓰던 --옵션 ...]
#   --v16-conf=FILE      v1.6의 application.conf를 v2 속성 파일로 바꾸고, 그 파일을 설정으로 써서 이관한다(DB 접속과 비밀 키도 그 파일에서 읽는다).
#   --v16-conf-out=FILE  변환한 파일의 위치(기본: ./yona-v16.properties). 비밀번호가 들어 있어 소유자만 읽도록 만든다.
#   --v16-conf-force     출력 파일이 이미 있어도 덮어쓴다(없으면 중단한다).
#   --v16-conf-only      설정만 변환하고 끝낸다(내용을 확인하거나 고친 뒤 --v16-conf 없이 다시 돌리려는 경우).
#   --skip-git-refs      Git 숨은 참조 이름 바꾸기를 건너뛴다(tools/migrate-git-refs.sh를 따로 돌릴 때). 서버에는 넘기지 않는다.
#   예)  scripts/migrate-v16.sh build/libs/yona-2.0.0.jar --v16-conf=/opt/yona-1.6/conf/application.conf --yona.data-dir=/var/yona
#        scripts/migrate-v16.sh build/libs/yona-2.0.0.jar --spring.config.additional-location=file:/etc/yona/   (이미 설정이 있는 경우)
# 주의: --server.port는 주지 않는다(이 스크립트가 --server.port=0을 붙인다). Java 25가 필요하다(JAVA_HOME을 쓴다).
# 종료 코드: 0 성공, 1 실패(데이터 이관은 실패하면 아무것도 바꾸지 않는다), 2 사용법 오류
set -euo pipefail

if [ "$#" -lt 1 ] || [ ! -f "$1" ]; then
  echo "사용법: $0 <yona.jar 경로> [--v16-conf=<application.conf>] [서버 옵션 ...]" >&2
  exit 2
fi

JAR="$1"
shift

CONF=""
CONF_OUT="./yona-v16.properties"
CONF_FORCE=""
CONF_ONLY=""
SKIP_REFS=""
DATA_DIR="${YONA_DATA_DIR:-}"
ARGS=()
for arg in "$@"; do
  case "$arg" in
    --v16-conf=*) CONF="${arg#--v16-conf=}" ;;
    --v16-conf-out=*) CONF_OUT="${arg#--v16-conf-out=}" ;;
    --v16-conf-force) CONF_FORCE="--force" ;;
    --v16-conf-only) CONF_ONLY="1" ;;
    --skip-git-refs) SKIP_REFS="1" ;;
    --yona.data-dir=*) DATA_DIR="${arg#--yona.data-dir=}"; ARGS+=("$arg") ;;
    --yona.data=*) DATA_DIR="${arg#--yona.data=}"; ARGS+=("$arg") ;;
    *) ARGS+=("$arg") ;;
  esac
done

JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"

if [ -n "$CONF" ]; then
  # 설정 변환은 스프링과 데이터베이스를 열지 않는다(부트 jar의 PropertiesLauncher로 변환기만 실행한다)
  "$JAVA" -Dloader.main=dev.yona.domain.upgrade.V16ConfigMain -cp "$JAR" \
    org.springframework.boot.loader.launch.PropertiesLauncher "$CONF" "$CONF_OUT" $CONF_FORCE
  if [ -n "$CONF_ONLY" ]; then exit 0; fi
  # 변환한 파일을 먼저 두어, 사용자가 직접 준 --spring.config.additional-location이 있으면 그것이 이긴다
  ARGS=("--spring.config.additional-location=optional:file:$CONF_OUT" "${ARGS[@]+"${ARGS[@]}"}")
elif [ -n "$CONF_ONLY" ]; then
  echo "--v16-conf-only에는 --v16-conf=<application.conf>가 필요합니다" >&2
  exit 2
fi

"$JAVA" -jar "$JAR" --yona.migrate=v16 --server.port=0 "${ARGS[@]+"${ARGS[@]}"}"

# 데이터 이관이 성공한 뒤에만 저장소의 숨은 참조 이름을 옮긴다(실패하면 위에서 set -e로 이미 끝났다)
if [ -n "$SKIP_REFS" ]; then
  echo "[v1.6 이관] Git 숨은 참조 이름 바꾸기를 건너뜁니다(--skip-git-refs). 나중에 tools/migrate-git-refs.sh <데이터 디렉터리>를 돌리십시오."
elif [ -z "$DATA_DIR" ]; then
  echo "[v1.6 이관] 데이터 디렉터리를 알 수 없어 Git 숨은 참조 이름 바꾸기를 건너뜁니다. 저장소를 복사한 뒤 tools/migrate-git-refs.sh <데이터 디렉터리>를 직접 돌리십시오(--yona.data-dir 또는 YONA_DATA_DIR로 알려 주면 이 스크립트가 함께 합니다)." >&2
elif [ ! -d "$DATA_DIR/repo/git" ]; then
  echo "[v1.6 이관] $DATA_DIR/repo/git이 없어 Git 숨은 참조 이름 바꾸기를 건너뜁니다. Git 저장소가 있으면 그 폴더에 복사한 뒤 tools/migrate-git-refs.sh $DATA_DIR 를 돌리십시오." >&2
else
  echo "[v1.6 이관] Git 풀 리퀘스트 숨은 참조 이름을 refs/yobi에서 refs/yona로 옮깁니다: $DATA_DIR"
  bash "$(cd "$(dirname "$0")/.." && pwd)/tools/migrate-git-refs.sh" "$DATA_DIR"
fi
